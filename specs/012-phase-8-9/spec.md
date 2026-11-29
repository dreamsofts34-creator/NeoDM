# Feature Specification: Phase 8 Hardening + Phase 9 Torrent (v2)

**Feature Branch**: `012-phase-8-9`

**Created**: 2026-11-27

**Status**: Draft

**Input**: Owner order 2026-11-27 (parallel spec lane, 24 h deadline): Phase 8 hardening + Phase 9 torrent, fast but NOTHING missed, no gaps.

**Sources**: `docs/plan.md` §8.1–§8.5 + §9.1–§9.2 (Rev 3, final 2026-11-25), `docs/architecture.md` §2.6, §4, §11, §12, §13, §14, `docs/features.md` §5, `docs/review.md` G-12, G-29, G-32–G-37, `.specify/memory/constitution.md`, spec 006 proof §7 (the 5% checkpoint-cost bar), spec 008 logs `spike-2-0-results-table.md` (2.0 spike, all OPEN), `open-on-device-rows.md` (27 open rows), `phase9-arbiter-handoff.md` (T029), `perf-budgets.md` (TARGET rows, uncalibrated), `~/workspace/research_notes/nia-beyond-idm-deep-research-20261126-0618/report.md` Sprint 5 / T16 (BitTorrent via libtorrent, Wi-Fi-only, behind a flag).

**Numbering (scoped to this spec):** FR-801–FR-8xx are Phase 8; FR-901–FR-9xx are Phase 9; SC-8.x / SC-9.x are this spec's success criteria. Numbers do NOT collide with spec 008 (its FR-801–FR-812 are 2.8's, scoped to that spec); every cross-spec reference carries its spec number.

**Workflow (owner order 2026-11-27):** docs only in this lane — no code changes, no builds, no test runs, no GitHub/CI. Implementation follows later in per-user-story chunks with compile checks only, then ONE verification gate + ONE proof report for 8–9 (same workflow as spec 008). Test names attribute failures to their phase (e.g. `CheckpointCostHarnessTest` = 8.1, `TorrentHarnessTest` = 9.2). There is no per-micro-phase proof.md, no per-micro-phase suite run, and no per-micro-phase gate in this spec.

## Scope boundary — what this combined spec is and is not

This spec finishes the product for release and then adds torrent:

- **Phase 8 (hardening, v1):** the checkpoint cost the 2.3 proof measured at ~13–25% over the 5% bar is closed to ≤5% without weakening the durability bound (8.1); every open on-device row — the 2.0 spike's six measurements and the 27 carried rows — is run as the release gate on real phones (8.2); the app is Play-ready (permissions audit, FGS declarations, Data safety, privacy policy, listing/IP policy, 16 KB alignment, edge-to-edge, boot/restart, storage destination, per-app language) (8.3); signed release builds with a versioning scheme, R8, changelog, staged rollout + rollback, and crash reporting (8.4); and a final readiness checklist that gates every production release (8.5).
- **Phase 9 (torrent, v2):** a decision gate that must pass before any torrent code ships — license, repository + pin, 16 KB, size, crash isolation, and a real torrent downloading on a real device (9.1); then the torrent engine in the isolated `:feature-torrent` module — magnet/.torrent/URL intake, file selection, the same list/queues/scheduler, the single global-bucket arbiter, peers/trackers/pieces, seeding limits, Wi-Fi-only behind a flag (9.2).

It does **not** build:

- **Phases 3–7.** UI (Phase 3), browser (Phase 4), extractors/HLS-DASH (Phase 5), NIA (Phase 6), remote/MCP (Phase 7) are separate specs. Phase 8's release gate *runs* their gates (browser web-compat 4.11, chaos, perf) but does not rebuild them; Phase 9's remote intake change is limited to accepting magnet/.torrent where Phase 7 returns "not supported" — the remote server itself is Phase 7's.
- **A second checkpoint design.** Phase 8 optimises the 2.3 checkpoint (bytes → force → Room commit, `PRAGMA synchronous = FULL`, WAL) — it does not replace it. Any candidate that changes the durability ordering is rejected outright (research Decision 8.1-3).
- **A second speed limiter, a second host-history table, a second supervisor.** The Phase 9 arbiter *replaces* the HTTP global bucket as the single global gate (one bucket, never two); `host_history`, the Supervisor, and the Doctor are reused unchanged.
- **YouTube downloading, NewPipe, yt-dlp.** Owner decision 2026-11-22, locked. Nothing in this spec reopens it.
- **Direct-APK / F-Droid as a release channel.** Plan §8.1 calls it an optional channel, not a requirement — it is not built here; the Alpha gate decides whether it is wanted.
- **The 0.5 14-day closed-test clock** (plan §8.3: the clock runs with Alpha). It needs the owner's Play account decision (personal vs organization — still open since 2026-11-26, "baad ma dekh len ge"), so it is an **owner open question**, not an implement task.
- **GeckoView, browser extensions, a password manager, RAR extraction, Click'n'Load, clipboard monitoring, Google-account sync.** Plan §8.4, decided against — recorded here, not built.
- **Billing / monetization.** Plan §8.5 (G-37): only feature flags (`Pro`-gated feature list) are kept separable in code. No billing SDK, no paywall, no ads in the download path — ever.

**Terminology (canonical, used identically in spec, plan, tasks, research, data-model, and contracts):** the **checkpoint** is one `force()` + one Room commit of a segment's durable offset; the **checkpoint cost** is the wall-time overhead of checkpointing versus suppressed checkpointing, measured exactly as sc007 measures it; the **durability bound** is the 2.3 promise (process-kill = zero re-downloaded bytes; power-loss ≤ one checkpoint interval × active segments + 128 KiB slack); the **release gate** is the 8.2 on-device checklist — a fail item blocks the release; the **arbiter** is the Phase 9 single global-bucket owner shared by HTTP and torrent; **seeding** is uploading after a torrent completes; a **piece** is a libtorrent-verified torrent unit; **resume data** is libtorrent's own persisted session state (NOT a Room table).

## Clarifications

### Resolved from project context (not re-asked)

- **The 5% bar is NOT relaxed.** Spec 006 proof §7 (owner-delegated decision 2026-11-27): the measured ~13–25% is the accepted baseline, phases are not blocked on it, the 5% bar stays as the Phase 8 hardening target, the checkpoint design is NOT reopened in Phase 2. Phase 8 is where it is closed — by measurement first, then by optimisation candidates that are each A/B-measured and kept or reverted.
- **sc007 is noise-dominated at 64 MiB.** The 2.3 proof records it plainly: sub-second localhost downloads, 2 passes / 8 fails with no code change between runs, "the bar itself is not stable at this file size on this hardware". Phase 8 does not pretend the 64 MiB number is stable — it adds a 1 GiB measurement (SC-8.3) as the hardening verdict and a checkpoint-path microbenchmark that attributes the cost instead of guessing at it.
- **The 2.0 spike stays OPEN until a phone runs it.** Six questions (UIDT screen-off 30+ min, dataSync FGS timeout, WorkManager 02:00 in Doze, exact-alarm → FGS, post-reboot, OEM killers) on Android 14/15/16. The ladder takes the conservative branch until a measurement lands; a measurement refines a branch but can never resurrect a removed promise ("02:00:00 exact start", "auto-start on reboot", "overnight without the user on every phone").
- **The 27 open on-device rows are the release gate's input, not a wish list.** Spec 008 T112 collected them (2.3 carried, 2.4 carried, 2.0 spike, 2.8 legs, 2.11 radio rows, 2.13 calibration, 2.1/2.2 carried). Phase 8.2 turns them into checklist items with a device, an Android version, a measurement, and evidence attached. A row is DONE only with a measurement + evidence; "it felt fine" is not a measurement.
- **Torrent is v2, after v1.** Plan §9 + release train (plan §8.3, FINAL): Alpha → v1.0 → v1.1 → v1.2 → v2 (Phase 9). No torrent code ships in any v1 release, and the 9.1 gate must pass before 9.2 starts.
- **jlibtorrent is MIT, libtorrent is BSD-3 — both permissive, verified 2026-11-27.** jlibtorrent's own README states MIT; libtorrent is BSD-3-clause. What is NOT on Maven Central is the current 2.x jlibtorrent — it ships from FrostWire's own Maven repository (or GitHub Packages), and this project's `settings.gradle.kts` sets `RepositoriesMode.FAIL_ON_PROJECT_REPOS`, so the repository must be declared centrally. The pin is decided at the 9.1 gate, not guessed now (research Decision 9.1-2).
- **16 KB page size is a Play hard requirement, not a nice-to-have.** Review G-32: targetSdk 35+ updates must support 16 KB; after 1 Feb 2027 non-compliant updates cannot be released. FrostWire's 3.0.3 notes say jlibtorrent ≥2.0.12.5 is built with NDK r28c with 16 KB max-page-size on 64-bit — Phase 9 verifies that claim on the actual artifact (APK Analyzer + 16 KB emulator), it does not trust the release note.
- **Seeding defaults OFF; torrent is Wi-Fi-only by default.** NIA v2 research T16: "Wi-Fi-only by default, no seeding by default". Seeding is opt-in with ratio/time caps, and seeding never auto-starts after reboot (the spec 006 T048 rule — no auto-start except through a ladder rung).
- **The arbiter is one bucket, never two.** Spec 008 T029 handoff: the 2.5 global bucket is HTTP-only until the arbiter exists; the arbiter owns the global bucket, the HTTP `SpeedLimiter`'s global bucket hands over to it (or is replaced by it), torrent never acquires from `SpeedLimiter` directly, and the full-speed-when-away bypass keeps working through the arbiter for both transports.
- **Versioning is owned by the release train, not by a placeholder.** `versionCode = 1`, `versionName = "0.1.0-alpha"` in the build-logic application plugin is a placeholder (its own comment says so). Phase 8 defines the scheme; no release ships on the placeholder.

### Adopted defaults (spec decisions, owner-changeable at plan review without redesign)

- **8.1 checkpoint candidates are measured in this order:** (a) batched Room commit — one transaction per checkpoint tick per download instead of one per segment; (b) coalesced fsync — one `force()` per `.part` file per tick instead of one per segment channel (segments share one file — verified in code); (c) skip no-op checkpoints — no force/commit when a segment wrote zero bytes since its last checkpoint. Each candidate is A/B-measured alone; a candidate that does not move the number is reverted, not kept "in case".
- **8.1 forbidden moves:** lengthening the checkpoint interval to chase the bar (it weakens the durability bound); dropping `force()` or `synchronous = FULL`; batching across downloads (a commit must never mix downloads); any change to the bytes → force → commit order.
- **8.2 reference device** is the 2.13 device: ≈2 GB RAM, A53-class quad-core, 720p. Release-gate Android versions: minSdk 29 (Android 10) + Android 12/13/14/15/16; Android 17 when a device exists. A gate run records device model + Android version per row.
- **8.4 versioning scheme:** `versionCode` is monotonic and encodes the release train (major × 1,000,000 + minor × 10,000 + patch × 100 + build); `versionName` is the train name (`1.0.0`, `1.1.0`, `1.2.0`, `2.0.0`, Alpha builds `1.0.0-alpha.N`). The scheme is fixed in this spec; the first real version is assigned at the Alpha gate.
- **8.4 rollback threshold:** staged rollout stops when crash-free sessions fall below 99.0% on the rollout cohort (adopted; Play vitals is the source). The threshold is a number in the rollout runbook, not a feeling.
- **9.2 minimum guaranteed torrent share** = max(64 KiB/s, 10% of the global cap) whenever a global cap is set. Below that, peers drop and the torrent stalls (Mister's documented warning, plan §9.2). When no global cap is set, torrent is uncapped except by its per-download cap.
- **9.2 arbiter update cadence** = 1 s: the arbiter recomputes the torrent `download_rate_limit` from the measured HTTP rate once per second. Faster would churn libtorrent's limiter; slower would let HTTP starve torrent (or vice versa) for too long.
- **9.2 release ABIs** = `arm64-v8a` + `armeabi-v7a`; debug adds `x86_64` for the emulator. The jlibtorrent AAR brings all ABIs; the filter keeps the AAB small on real phones.
- **9.2 seeding caps (when the user opts in):** ratio limit 1.0, time limit 60 minutes, both user-changeable; seeding stops on metered networks unless the user explicitly allows it; seeding never starts without the user turning it on for that torrent (or the global toggle).

## User Scenarios & Testing *(mandatory)*

The "user" of Phase 8 is the owner shipping v1 and the beta tester on a real phone; the "user" of Phase 9 is the person downloading a torrent on the same phone, in the same list as their HTTP downloads. Nothing in Phase 8 adds a user-facing downloads screen (Phase 3 owns that); Phase 8's visible surfaces are the release artifacts, the rollout runbook, and the known-issues list. Phase 9's visible surfaces are the torrent intake flow, the per-torrent detail (peers/trackers/pieces), and the seeding controls.

### 8.1 — Checkpoint hardening (the 5% bar)

#### User Story 8.1 — The checkpoint cost is measured honestly, at a size where the number is stable (Priority: P1)

The 64 MiB sc007 number jumps around (2 passes / 8 fails, no code change) because the downloads are sub-second on localhost. Before any optimisation, the cost is re-measured at 1 GiB with a warm harness, medians over 10 runs, enabled-vs-suppressed — plus a checkpoint-path microbenchmark that isolates what one tick costs (fsync + Room transaction), so the optimisation targets the real cost instead of a guess.

**Independent Test**: Harness 1 GiB file, warm: 10 enabled runs + 10 suppressed runs, medians; cost = (enabled − suppressed) / suppressed. Microbenchmark: per-tick cost of `force()` and of the Room commit, measured alone.

**Acceptance Scenarios**:

1. **Given** the 1 GiB harness file and a warm harness, **When** the cost is measured over 10 runs per side, **Then** the reported number is a median with the run-to-run spread attached — a single run is never reported as the cost.
2. **Given** the microbenchmark, **When** one checkpoint tick is costed, **Then** the fsync share and the Room-transaction share are reported separately, so the optimisation order is evidence, not instinct.
3. **Given** the 64 MiB sc007, **When** it is re-run in the same gate, **Then** its result is reported alongside the 1 GiB number with the noise note — it is not silently passed, and it is not silently dropped.

#### User Story 8.2 — Checkpoints get cheaper without getting weaker (Priority: P1)

Each optimisation candidate — batched Room commit, coalesced fsync, skip no-op checkpoints — is applied alone and A/B-measured. The durability promise does not move: process-kill still means zero re-downloaded bytes, power-loss still means at most one interval × active segments + 128 KiB slack, and the no-fsync variant still fails the bound (proving the ordering still matters).

**Independent Test**: For each candidate: 1 GiB A/B (candidate on vs off, medians over 10 runs) + SC-002 bound re-proof + kill-mid-download zero-re-download proof.

**Acceptance Scenarios**:

1. **Given** a candidate applied alone, **When** the 1 GiB A/B is measured, **Then** the candidate is kept only if it moves the cost down by more than the run-to-run noise; otherwise it is reverted.
2. **Given** any candidate kept, **When** the SC-002 bound is re-proven, **Then** re-requested bytes per active segment are still ≤ interval × measured per-segment throughput + 128 KiB slack.
3. **Given** any candidate kept, **When** a download is killed mid-transfer and resumed, **Then** zero bytes are re-downloaded and the hash matches.
4. **Given** the no-fsync test variant, **When** it runs against the optimised code, **Then** it still fails the bound as required — the ordering (bytes → force → commit) is intact.
5. **Given** a candidate that would lengthen the checkpoint interval, drop `force()`, or drop `synchronous = FULL`, **When** it is proposed, **Then** it is rejected without measurement — these are forbidden moves, not candidates.

#### User Story 8.3 — The 5% bar is met at 1 GiB (Priority: P1)

After the kept candidates, the 1 GiB checkpoint cost is ≤5%. That is the hardening target the 2.3 proof set. The 64 MiB sc007 is reported with it; if it still reads above 5% on sub-second runs, the proof shows the noise analysis rather than claiming a pass.

**Independent Test**: 1 GiB harness, warm, medians over 10 runs per side: cost ≤5%.

**Acceptance Scenarios**:

1. **Given** the optimised checkpoint path, **When** the 1 GiB cost is measured (10-run medians), **Then** it is ≤5%.
2. **Given** the same gate, **When** the 64 MiB sc007 runs, **Then** its result is reported with the per-run spread; a pass is claimed only on the numbers, never on a single good run.
3. **Given** the bar is met, **When** the proof is written, **Then** it names which candidates were kept, which were reverted, and the measured cost of each — the optimisation is auditable, not a mystery.

### 8.2 — On-device release gate

#### User Story 8.4 — The 2.0 spike is finally measured (Priority: P1)

The six spike questions get real answers on real phones (Android 14/15/16): UIDT screen-off 30+ min, dataSync FGS timeout, WorkManager 02:00 in Doze, exact-alarm → FGS, post-reboot, OEM killers. Each row records device, Android version, measurement, and evidence. A measurement refines the ladder's conservative branch; it never resurrects a removed promise.

**Independent Test**: One long download per question on each Android version; JobScheduler dumps / service lifecycle log / WorkManager diagnostics / Room dump as evidence per the spike table.

**Acceptance Scenarios**:

1. **Given** a phone on Android 14/15/16, **When** the UIDT screen-off run completes, **Then** the table records bytes transferred over 30+ min screen-off and whether the job survived — with the JobScheduler dump attached.
2. **Given** the FGS-timeout run, **When** it ends, **Then** the table records time to `onTimeout` and whether the pause-checkpoint completed before the service stopped.
3. **Given** the 02:00 Doze run, **When** it ends, **Then** the table records ran / deferred / refused, delay to first run, and the notification shown.
4. **Given** the exact-alarm runs (grant / no grant), **When** they end, **Then** the table records FGS-started vs fallback-taken for each.
5. **Given** the post-reboot run, **When** it ends, **Then** the table records rows + offsets after reboot, WorkManager state, and whether anything started before a user tap (an auto-start is a defect, not a design change).
6. **Given** the OEM-killer runs, **When** they end, **Then** the table records per-OEM which behaviours stopped a chunk and whether tap-to-resume recovered it.

#### User Story 8.5 — The carried device rows are closed or kept open honestly (Priority: P1)

The 27 open rows from spec 008 T112 (2.3 carried, 2.4 carried, 2.8 legs, 2.11 radio rows, 2.13 calibration, 2.1/2.2 carried) are each run on a phone or explicitly kept open with the reason named. No row is claimed from harness evidence.

**Independent Test**: Per-row device run with measurement + evidence; the gate report lists every row as DONE (with evidence) or OPEN (with reason).

**Acceptance Scenarios**:

1. **Given** the 2.3 carried rows, **When** the gate runs, **Then** literal kill -9, `adb reboot` + true power-cycle, the LOW-tier checkpoint bound, and the 1 GiB benchmark each have a measurement or a named open reason.
2. **Given** the 2.11 radio rows, **When** the gate runs, **Then** Wi-Fi → mobile switch, Wi-Fi off/on, and a real captive-portal sign-in each have a measurement or a named open reason.
3. **Given** the 2.13 calibration rows, **When** the gate runs, **Then** cold start, jank, install size, and idle memory are MEASURED on the reference device (or the budget stays TARGET and the release notes say so).
4. **Given** any row that cannot run (no device, no portal, no OEM phone), **When** the gate closes, **Then** the row is listed OPEN with the blocker — never silently dropped, never claimed.

#### User Story 8.6 — Chaos on the real device, no data loss (Priority: P1)

The chaos suite (architecture §13.7) runs on the device: worker kill, DB corrupt, `.part` delete/truncate, disk-full, network flap, browser-process kill, module `start()` throw. Every scenario ends with no data loss, bounded recovery, and a matching hash.

**Independent Test**: Each FaultInjector scenario on the device; final file hash vs source; HealLog entries present.

**Acceptance Scenarios**:

1. **Given** a device chaos run, **When** each scenario completes, **Then** no user data is lost and the final hash matches the source.
2. **Given** a corrupt DB on the device, **When** the Doctor runs, **Then** the app rebuilds from the journal snapshot and the user sees the rebuild state (2.12's surfacing), with `.part` bytes untouched.
3. **Given** Safe Mode triggered on the device, **When** the app runs, **Then** only `safeModeEligible` modules run, the banner shows, and diagnostics export works.

#### User Story 8.7 — The low-end reference device is the performance judge (Priority: P1)

Perf budgets stop being TARGETs: cold start, jank, install size, idle memory, 1 GiB wall time, and 4-parallel-files wall time are measured on the reference device (≈2 GB RAM, A53-class, 720p) with the Macrobenchmark harness and the Baseline Profile applied. A budget breach fails the release, not just the CI job.

**Independent Test**: `:macrobenchmark:connectedCheck` on the reference device; `check_budgets.py` against `perf-budgets.md`.

**Acceptance Scenarios**:

1. **Given** the reference device, **When** the Macrobenchmark scenarios run, **Then** cold start ≤ ~1.5 s and jank < ~5% are measured values, not targets.
2. **Given** the same run, **When** install size and idle memory are measured, **Then** `perf-budgets.md` records MEASURED values with device + date (the TBD rows are closed).
3. **Given** a budget breach, **When** the gate runs, **Then** the release is blocked and the breach names the budget and the measured value.

### 8.3 — Play Store distribution

#### User Story 8.8 — No permission or declaration is a surprise (Priority: P1)

The manifest is audited: no `MANAGE_EXTERNAL_STORAGE`, no AccessibilityService, no executable-code download (filter lists / extractors are data, shipped with the app — never remote code). Every FGS type is declared with its justification; `SCHEDULE_EXACT_ALARM` is optional with its declaration; the Data safety form and privacy policy match what the app actually does (including torrent P2P traffic in v2).

**Independent Test**: Manifest + permissions audit report; Play Console declarations pack reviewed against the audit.

**Acceptance Scenarios**:

1. **Given** the manifest, **When** it is audited, **Then** the audit report lists every permission and FGS type with its justification, and the forbidden three (above) are absent.
2. **Given** the Data safety form, **When** it is compared with the app, **Then** every data type the app collects, shares, or sends (including MCP/remote traffic and torrent peer traffic) is declared — nothing the app does is missing from the form.
3. **Given** the privacy policy, **When** it is read, **Then** it states plainly what leaves the device (MCP/remote reads file names; torrent peers see the info-hash) in the same words the in-app note uses.

#### User Story 8.9 — The listing cannot get the app banned (Priority: P1)

Listing copy, screenshots, and the copyright/IP policy never promise "download from any site" or any unauthorised-download encouragement; DRM exclusion and the site-gate (plan §5.6) are recorded. The listing is reviewed against Play's unauthorised-download and IP rules before it ships.

**Independent Test**: Listing copy review against the Play policy checklist; screenshots checked for infringing content.

**Acceptance Scenarios**:

1. **Given** the listing copy, **When** it is reviewed, **Then** no phrase encourages downloading from a site without authorisation, and the IP policy record is attached.
2. **Given** the screenshots, **When** they are reviewed, **Then** they show the app's own UI and lawful content only.
3. **Given** a policy question with no clear answer, **When** it is raised, **Then** it is recorded as an open question for the owner — never silently resolved in the listing's favour.

### 8.4 — Release pipeline

#### User Story 8.10 — A release build is signed, versioned, and small (Priority: P1)

Signed release builds (keystore never in the repo), the versioning scheme from this spec, R8 full mode with rules that keep the app working, and an AAB. The size is measured and recorded; the torrent AAR's ABI filter keeps v2's AAB from ballooning.

**Independent Test**: Release AAB builds, installs, and runs on the reference device; APK Analyzer size report; R8 mapping file retained.

**Acceptance Scenarios**:

1. **Given** the signing setup, **When** a release build runs, **Then** it is signed with the release key, the keystore is not in the repo, and the build fails loudly if the key is absent (never silently signs debug).
2. **Given** the versioning scheme, **When** a release is cut, **Then** `versionCode` is monotonic and `versionName` matches the train name — the `0.1.0-alpha` placeholder never ships.
3. **Given** R8 full mode, **When** the release build runs, **Then** the app works end-to-end on the reference device (downloads, resume, publish) and the mapping file is retained for the release.
4. **Given** the AAB, **When** its size is measured, **Then** the size is recorded in `perf-budgets.md` as the install-size measurement (closing the TBD row).

#### User Story 8.11 — Rollout is staged and stoppable (Priority: P1)

Changelog per release, staged rollout through Play, and a rollback plan: when crash-free sessions fall below 99.0% on the rollout cohort, the rollout stops. Safe Mode and diagnostics export are verified working before the rollout starts — they are the recovery path if the rollout goes wrong.

**Independent Test**: Rollout runbook walkthrough (dry run, no Play publish): changelog present, staged percentages defined, stop threshold wired to Play vitals, Safe Mode + diagnostics export verified on the release build.

**Acceptance Scenarios**:

1. **Given** a release, **When** it is prepared, **Then** a changelog exists that lists what changed in user words (no "bug fixes and improvements" as the whole entry).
2. **Given** the rollout plan, **When** it is read, **Then** it names the staged percentages and the 99.0% crash-free stop threshold with its Play vitals source.
3. **Given** the release build, **When** Safe Mode is triggered and diagnostics are exported, **Then** both work — the recovery path is proven before users get the build.

#### User Story 8.12 — Crashes are seen, not guessed (Priority: P2)

Crash/ANR reporting (Play vitals, per plan §3.9) and a crash-free-sessions record exist from the first beta. A release without crash reporting is not a release.

**Independent Test**: Beta cohort crash-free sessions visible in Play vitals (or the chosen tool) for the Alpha build.

**Acceptance Scenarios**:

1. **Given** the Alpha build in the hands of testers, **When** a crash happens, **Then** it appears in the crash record with a stack trace — no crash is invisible.
2. **Given** the crash record, **When** a release is judged, **Then** the crash-free-sessions number is quoted from the record, never estimated.

### 8.5 — Final readiness checklist

#### User Story 8.13 — Nothing ships until the checklist is green (Priority: P1)

The final readiness checklist (plan §8.5) gates every production release: quality gates (5) pass; chaos + perf + browser gates pass; Play declarations complete; signed release build run on the reference device; rollback plan ready; known-issues list updated. A single red item blocks the release.

**Independent Test**: The checklist, filled in for the release, with evidence attached per item.

**Acceptance Scenarios**:

1. **Given** a release candidate, **When** the checklist is filled in, **Then** every item is pass with evidence, or the release does not ship.
2. **Given** the known-issues list, **When** it is updated, **Then** it names the browser-compat limits and the execution ladder's limits honestly (plan §8.5).

#### User Story 8.14 — The platform details are checked, not assumed (Priority: P2)

16 KB alignment (APK Analyzer + 16 KB emulator smoke), edge-to-edge + predictive back, boot/restart queue behaviour, SD/SAF destination + FileProvider open/share, per-app language (`localeConfig`, RTL), and the monetisation-ready feature-flag separation are each verified on the release build.

**Independent Test**: Per-item verification on the release build (APK Analyzer output, emulator smoke, device checks).

**Acceptance Scenarios**:

1. **Given** the release AAB, **When** APK Analyzer checks it, **Then** every native library is 16 KB-aligned (and the 16 KB emulator smoke test passes).
2. **Given** the release build on Android 15+, **When** it is used, **Then** edge-to-edge insets and predictive back work on the Compose screens (browser, dialogs).
3. **Given** a reboot, **When** the app restarts, **Then** the queue state matches the ladder (resume notification / WorkManager re-schedule, no FGS start, no auto-start).
4. **Given** an SD card / SAF folder destination, **When** a download completes there, **Then** it publishes and opens/shares via `FileProvider`/MediaStore URI (never a raw path), with a clean error when space runs out.
5. **Given** the per-app language setting, **When** it is changed, **Then** the app follows it (Urdu/English/Arabic, RTL where it applies).
6. **Given** the codebase, **When** it is grepped, **Then** `Pro`-gated features are behind separable feature flags and no billing SDK is present.

### 9.1 — Decision gate (must pass before any torrent code ships)

#### User Story 9.1 — The torrent decision is written down, with proof (Priority: P1)

The gate decides the engine (plan §9.1's three routes) on evidence: the license check (jlibtorrent MIT, libtorrent BSD-3, with attribution text), the repository + exact pin verified to exist, the 16 KB claim verified on the actual artifact, the size impact measured, and one real torrent downloading on a real device. The decision is a written record — route, version, evidence — not a verbal "JNI is fine".

**Independent Test**: License texts read from the resolved artifacts; the pin resolved from the declared repository; APK Analyzer alignment output; AAB size delta; a real torrent completing on a real device.

**Acceptance Scenarios**:

1. **Given** the resolved jlibtorrent artifacts, **When** their licenses are read, **Then** the gate record names jlibtorrent MIT + libtorrent BSD-3 with the attribution text that ships in the app — and no GPL component is present.
2. **Given** the FrostWire Maven repository, **When** the pin is resolved, **Then** the exact version exists in that repository (verified at gate time, not from a snippet) and the repository is declared centrally (the project forbids per-project repos).
3. **Given** the native libraries, **When** APK Analyzer checks them, **Then** the 64-bit `.so` files are 16 KB-aligned; a failure here fails the gate.
4. **Given** the spike build, **When** a real torrent downloads on a real device, **Then** the file completes with matching piece hashes and the size delta is recorded.
5. **Given** a native crash during the spike, **When** it happens, **Then** the crash is contained to the torrent session (the app process survives or the containment gap is recorded as a gate failure — never silently absorbed).
6. **Given** the three routes, **When** the gate decides, **Then** the record states the chosen route and why the others were rejected (Rust core: second toolchain + breaks "all Kotlin"; defer: only if the spike fails).

### 9.2 — Torrent implementation (after the gate)

#### User Story 9.2 — A torrent is a download like any other (Priority: P1)

Magnet links, `.torrent` files, and torrent URLs are accepted; the torrent appears in the same list, queues, and scheduler as HTTP downloads, with the same states (QUEUED → RUNNING → PAUSED → VERIFYING → PUBLISHING → COMPLETED) and the same publish path. A torrent row is a downloads row — not a parallel universe.

**Independent Test**: Magnet add → download → pause/resume → complete → publish; the row, states, and published file are the same shapes as an HTTP download's.

**Acceptance Scenarios**:

1. **Given** a magnet link, **When** it is added, **Then** the torrent appears in the list in QUEUED with its name and size once metadata arrives.
2. **Given** a `.torrent` file, **When** it is added, **Then** the file-selection flow opens before the download starts.
3. **Given** a torrent URL, **When** it is added, **Then** the `.torrent` is fetched (Wi-Fi-only flag applies to the fetch too) and the same flow follows.
4. **Given** a running torrent, **When** it is paused and resumed, **Then** it resumes from libtorrent's resume data — no pieces are re-downloaded.
5. **Given** a completed torrent, **When** it publishes, **Then** it goes through the same single-pass verify+publish (SHA-256, `actualHash` recorded) and lands in MediaStore like an HTTP download.
6. **Given** a magnet/.torrent added before Phase 9 (remote/MCP), **When** it arrives, **Then** it no longer gets the "not supported" error — the remote contract accepts torrent intake.

#### User Story 9.3 — The user picks which files (Priority: P1)

Before a torrent starts, the user sees its file list (names + sizes) and picks which files to download. Unselected files are never fetched. The selection survives a restart.

**Independent Test**: Multi-file torrent: select a subset, download, assert only selected files exist complete; restart the app, assert the selection is unchanged.

**Acceptance Scenarios**:

1. **Given** a multi-file torrent, **When** the selection flow opens, **Then** every file is listed with name and size, all selected by default.
2. **Given** a subset selected, **When** the download runs, **Then** only selected files are fetched (unselected files have zero bytes).
3. **Given** a selection saved, **When** the app restarts, **Then** the selection is unchanged (persisted, not session state).

#### User Story 9.4 — One global cap governs HTTP and torrent together (Priority: P1)

The arbiter owns the single global bucket. A global cap binds the sum of HTTP + torrent traffic; torrent gets its minimum guaranteed share so peers do not drop it; the full-speed-when-away bypass works for both transports. There are never two global buckets.

**Independent Test**: Harness HTTP download + a torrent (or a simulated torrent load) under one global cap: combined rate within ±10% of the cap; torrent rate never below its guaranteed share while HTTP is active; bypass lifts both.

**Acceptance Scenarios**:

1. **Given** a global cap and an active HTTP download + an active torrent, **When** both run, **Then** their combined measured rate is within ±10% of the cap.
2. **Given** HTTP saturating the cap, **When** a torrent runs alongside, **Then** the torrent still gets at least its minimum guaranteed share (max(64 KiB/s, 10% of the cap)).
3. **Given** the arbiter recomputing once per second, **When** HTTP traffic changes, **Then** the torrent `download_rate_limit` follows within ~1 s (never frozen, never chattering).
4. **Given** full-speed-when-away enabled and presence away, **When** both transports run, **Then** both run uncapped; when presence returns, the cap binds both again.
5. **Given** the codebase, **When** it is grepped, **Then** no second global bucket exists and torrent never acquires from `SpeedLimiter` directly.

#### User Story 9.5 — The user sees peers, trackers, and pieces (Priority: P2)

A torrent's detail shows peers (count + states), tracker status, and a piece map. The numbers come from the libtorrent session, not from guesses. The UI uses the design tokens; it does not invent a new visual language.

**Independent Test**: Active torrent: peer count > 0, tracker status shown, piece map fills as pieces complete; values match the session's reported state.

**Acceptance Scenarios**:

1. **Given** an active torrent, **When** its detail opens, **Then** peer count, tracker status, and the piece map are shown and update as the download progresses.
2. **Given** a stalled torrent (no peers), **When** its detail opens, **Then** it says so plainly (no peers) instead of showing a fake speed.

#### User Story 9.6 — Seeding is the user's choice, never a surprise (Priority: P2)

Seeding is OFF by default. When the user opts in, ratio and time caps apply, seeding stops on metered networks unless explicitly allowed, and seeding never auto-starts after reboot. Seeding runs under the execution ladder (dataSync FGS) with its Play declaration — a long seed is a long foreground service, and the user is told.

**Independent Test**: Completed torrent, seeding default OFF → no upload traffic; opt in with ratio 1.0 → upload stops at ratio 1.0; reboot → seeding does not resume by itself.

**Acceptance Scenarios**:

1. **Given** a completed torrent, **When** seeding is at its default, **Then** no upload traffic happens.
2. **Given** seeding opted in with a ratio cap, **When** the ratio is reached, **Then** seeding stops for that torrent.
3. **Given** seeding opted in with a time cap, **When** the time is reached, **Then** seeding stops for that torrent.
4. **Given** seeding running, **When** the network becomes metered, **Then** seeding stops unless the user explicitly allowed metered seeding.
5. **Given** a reboot, **When** the app restarts, **Then** no torrent starts seeding by itself (spec 006 T048 rule).

#### User Story 9.7 — Torrents stay on Wi-Fi unless the user says otherwise (Priority: P1)

Torrent downloads (including magnet metadata fetch) are Wi-Fi-only by default, behind a user flag. A torrent that meets mobile data waits — it never silently spends mobile data. The flag is global + per-torrent, like the HTTP rule.

**Independent Test**: Wi-Fi-only torrent on mobile data → WAITING_NETWORK with the metered reason; allow mobile data → it runs.

**Acceptance Scenarios**:

1. **Given** a torrent on mobile data with the default flag, **When** it would start, **Then** it waits in `WAITING_NETWORK` (metered reason) and downloads nothing.
2. **Given** the user allowing mobile data for that torrent, **When** it runs, **Then** it downloads on mobile data.
3. **Given** a magnet link added on mobile data, **When** metadata fetch would start, **Then** the Wi-Fi-only flag applies to the fetch too — no silent metadata download.

#### User Story 9.8 — A torrent behind a flag, off until the gate passes (Priority: P1)

The whole torrent feature sits behind a flag, default OFF until the 9.1 gate passes. With the flag OFF, magnet/.torrent intake returns the clear "not supported yet" state and no torrent code runs. The flag gates intake + engine start, not the module's presence in the build.

**Independent Test**: Flag OFF → magnet add returns the not-supported state; no libtorrent session is created (verified by grep + runtime check). Flag ON (post-gate) → intake works.

**Acceptance Scenarios**:

1. **Given** the flag OFF, **When** a magnet link is added, **Then** the user gets a clear "torrent support is not enabled" state — not a crash, not a silent queue entry.
2. **Given** the flag OFF, **When** the app runs, **Then** no libtorrent session exists and no torrent traffic happens.
3. **Given** the flag ON after the gate, **When** a torrent is added, **Then** the full flow works (US-9.2).

## Functional Requirements

### Phase 8 — Hardening

**8.1 Checkpoint hardening (the 5% bar)**

- **FR-801**: The checkpoint cost is measured at 1 GiB (harness, warm, 10-run medians per side, enabled vs suppressed) and reported with the run-to-run spread; a single run is never the reported cost.
- **FR-802**: A checkpoint-path microbenchmark measures one tick's `force()` cost and one tick's Room-commit cost separately, so the optimisation order is evidence.
- **FR-803**: The 64 MiB sc007 keeps running in the same gate and is reported with its per-run spread and the noise note; it is neither silently passed nor silently dropped.
- **FR-804**: Batched Room commit — one transaction per checkpoint tick per download, carrying every active segment's offset — replaces one transaction per segment per tick.
- **FR-805**: Coalesced fsync — one `force()` per `.part` file per checkpoint tick instead of one per segment channel (segments share one file); the force still happens before any offset commit of that tick.
- **FR-806**: No-op checkpoint skip — a segment that wrote zero bytes since its last checkpoint performs no `force()` and no commit on that tick.
- **FR-807**: Each candidate (FR-804, FR-805, FR-806) is A/B-measured alone at 1 GiB; a candidate is kept only if it moves the cost down by more than the run-to-run noise, otherwise reverted.
- **FR-808**: Forbidden moves (never measured, never built): lengthening the checkpoint interval; dropping `force()`; dropping `PRAGMA synchronous = FULL`; batching commits across downloads; changing the bytes → force → commit order.
- **FR-809**: After any kept candidate, the SC-002 durability bound is re-proven (re-requested ≤ interval × measured per-segment throughput + 128 KiB slack per active segment).
- **FR-810**: After any kept candidate, kill-mid-download still means zero bytes re-downloaded and a matching hash.
- **FR-811**: After any kept candidate, the no-fsync test variant still fails the bound as required (the ordering proof stays live).
- **FR-812**: The 1 GiB checkpoint cost after optimisation is ≤5% (10-run medians). This is the hardening target; the proof names kept vs reverted candidates with their measured costs.

**8.2 On-device release gate**

- **FR-813**: The 2.0 spike's six questions are measured on Android 14/15/16 with device, version, measurement, and evidence recorded per the spike table; a measurement refines a conservative branch and never resurrects a removed promise.
- **FR-814**: Every one of the 27 carried on-device rows (spec 008 T112) is run on a phone or listed OPEN with the blocker named; no row is claimed from harness evidence.
- **FR-815**: The chaos suite (architecture §13.7 — worker kill, DB corrupt, `.part` delete/truncate, disk-full, network flap, browser-process kill, module `start()` throw) runs on the device; every scenario ends with no data loss, bounded recovery, and a matching hash.
- **FR-816**: A corrupt DB on the device is rebuilt from the journal snapshot with `.part` bytes untouched, and the rebuild state is surfaced to the user (2.12's surfacing).
- **FR-817**: Safe Mode on the device runs only `safeModeEligible` modules, shows the banner, and diagnostics export works.
- **FR-818**: Perf budgets are measured on the reference device (≈2 GB RAM, A53-class, 720p) with `:macrobenchmark:connectedCheck` and the Baseline Profile applied: cold start ≤ ~1.5 s, jank < ~5%, install size and idle memory recorded as MEASURED (closing the TBD rows), 1 GiB wall time and 4-parallel-files wall time recorded.
- **FR-819**: A budget breach blocks the release and names the budget and the measured value (`check_budgets.py` fails loudly; a missing measurement is a failure, never a silent pass).

**8.3 Play Store distribution**

- **FR-820**: A manifest/permissions audit report lists every permission and FGS type with its justification, including the demo videos Play requires for FGS declarations (dataSync; `specialUse` for the MCP/remote server if declared); `MANAGE_EXTERNAL_STORAGE`, AccessibilityService, and executable-code download are absent.
- **FR-821**: The Data safety form declares every data type the app collects, shares, or sends — including MCP/remote traffic and (v2) torrent peer traffic.
- **FR-822**: The privacy policy states in plain words what leaves the device (MCP/remote reads file names; torrent peers see the info-hash), in the same words as the in-app note.
- **FR-823**: Listing copy, screenshots, and the copyright/IP policy contain no unauthorised-download encouragement and no infringing content; DRM exclusion and the site-gate (plan §5.6) are recorded.
- **FR-824**: A Play-policy question with no clear answer is recorded as an open question for the owner, never silently resolved in the listing's favour.

**8.4 Release pipeline**

- **FR-825**: Release builds are signed with the release key; the keystore is never in the repo; a build without the key fails loudly (never silently signs debug).
- **FR-826**: Versioning follows this spec's scheme: monotonic `versionCode` (major × 1,000,000 + minor × 10,000 + patch × 100 + build), `versionName` from the train name; the `0.1.0-alpha` placeholder never ships.
- **FR-827**: R8 full mode with rules that keep the app working end-to-end on the reference device; the mapping file is retained per release.
- **FR-828**: The release AAB builds, installs, and runs on the reference device; its size is recorded in `perf-budgets.md` as the install-size measurement.
- **FR-829**: Every release has a changelog in user words (no "bug fixes and improvements" as the whole entry).
- **FR-830**: Staged rollout through Play with named percentages and the 99.0% crash-free-sessions stop threshold sourced from Play vitals.
- **FR-831**: Safe Mode + diagnostics export are verified working on the release build before the rollout starts.
- **FR-832**: Crash/ANR reporting (Play vitals, plan §3.9) is live from the first beta; crash-free sessions are quoted from the record, never estimated.
- **FR-833**: The MCP-SDK pin in the version catalog is reviewed at every release (the SDK moves fast — quarterly upgrade budget, plan §8.3); the review records the pinned version, the latest stable version, and whether an upgrade is due — an unreviewed pin never ships.

**8.5 Final readiness checklist**

- **FR-834**: The plan §8.5 readiness checklist gates every production release: quality gates (5) pass; chaos + perf + browser gates pass; Play declarations complete; signed release build run on the reference device; rollback plan ready; known-issues list updated. One red item blocks the release.
- **FR-835**: The known-issues list names the browser-compat limits and the execution ladder's limits honestly.
- **FR-836**: Every native library in the release AAB is 16 KB-aligned (APK Analyzer) and the 16 KB emulator smoke test passes.
- **FR-837**: Edge-to-edge insets + predictive back work on the Compose screens (browser, dialogs) on Android 15+.
- **FR-838**: After reboot, the queue state matches the ladder (resume notification / WorkManager re-schedule, no FGS start, no auto-start).
- **FR-839**: SD card / SAF folder destinations publish and open/share via `FileProvider`/MediaStore URI (never a raw path), with a clean error when space runs out.
- **FR-840**: Per-app language (`localeConfig`, Urdu/English/Arabic, RTL where it applies) is honoured.
- **FR-841**: `Pro`-gated features sit behind separable feature flags and no billing SDK is present (G-37).

### Phase 9 — Torrent

**9.1 Decision gate**

- **FR-901**: The gate record names the resolved jlibtorrent license (MIT) + libtorrent license (BSD-3) with the attribution text that ships in the app; no GPL component is present.
- **FR-902**: The jlibtorrent pin is verified to exist in the declared repository at gate time; the repository is declared centrally (`FAIL_ON_PROJECT_REPOS` forbids per-project repos) and content-filtered to `com.frostwire`.
- **FR-903**: The 64-bit native libraries of the pinned artifact are verified 16 KB-aligned (APK Analyzer); a failure fails the gate.
- **FR-904**: The spike proves one real torrent downloads on a real device with matching piece hashes; the AAB size delta is recorded.
- **FR-905**: A native crash during the spike is contained to the torrent session (the app process survives) or the containment gap is recorded as a gate failure.
- **FR-906**: The gate record states the chosen route (JNI/libtorrent) and why the others were rejected (Rust core: second toolchain, breaks "all Kotlin"; defer: only if the spike fails).

**9.2 Torrent implementation**

- **FR-907**: `TorrentEngine` lives in the isolated `:feature-torrent` module and speaks the core-engine event model (`DownloadEvent`); a torrent row is a `downloads` row with `transferKind = TORRENT` (already in the enum) and `transport = TORRENT` (new enum value).
- **FR-908**: Magnet / `.torrent` / torrent-URL intake; the file-selection flow opens before a torrent starts; a torrent URL fetch obeys the Wi-Fi-only flag.
- **FR-909**: File selection is per-file (name + size listed, all selected by default, subset selectable); unselected files are never fetched; the selection is persisted and survives restart.
- **FR-910**: Pause/resume uses libtorrent resume data — no pieces are re-downloaded on resume.
- **FR-911**: A completed torrent publishes through the same single-pass verify+publish (SHA-256, `actualHash` recorded) into MediaStore.
- **FR-912**: Remote/MCP intake accepts magnet/.torrent after Phase 9 (the Phase 7 "not supported" path is updated, not left to contradict the feature).
- **FR-913**: The arbiter owns the single global bucket; the HTTP `SpeedLimiter`'s global bucket hands over to it (or is replaced by it); there are never two global buckets; torrent never acquires from `SpeedLimiter` directly.
- **FR-914**: The torrent rate = global budget − measured HTTP actual, recomputed once per second; the torrent rate never falls below its minimum guaranteed share (max(64 KiB/s, 10% of the global cap)) while a global cap is set.
- **FR-915**: Full-speed-when-away bypass works through the arbiter for both transports (presence + toggle gate the global cap, HTTP and torrent alike).
- **FR-916**: Per-torrent detail shows peers, tracker status, and a piece map from the libtorrent session; a peerless torrent says so plainly.
- **FR-917**: Seeding defaults OFF; opt-in seeding honours ratio cap (default 1.0) and time cap (default 60 min), both user-changeable; seeding stops on metered networks unless explicitly allowed; seeding never auto-starts after reboot.
- **FR-918**: Seeding runs under the execution ladder (dataSync FGS) with its Play declaration; the user is told a long seed is a long foreground service.
- **FR-919**: Torrents are Wi-Fi-only by default (global + per-torrent flag); a torrent on mobile data waits in `WAITING_NETWORK` (metered reason) and downloads nothing; the magnet metadata fetch obeys the same flag.
- **FR-920**: The whole torrent feature sits behind a flag, default OFF until the 9.1 gate passes; flag OFF means clear "not supported yet" state on intake and no libtorrent session is created.
- **FR-921**: Release ABIs are `arm64-v8a` + `armeabi-v7a` (debug adds `x86_64` for the emulator); the AAB size delta is recorded at the gate.

## Success Criteria

### Phase 8

- **SC-8.1**: 1 GiB checkpoint cost measured (10-run medians, warm harness) with the run-to-run spread attached; fsync share and Room share reported separately (FR-801, FR-802).
- **SC-8.2**: Each kept optimisation candidate has a 1 GiB A/B showing it moves the cost down beyond noise; each reverted candidate is named with its measured (non-)effect (FR-804–FR-807).
- **SC-8.3**: 1 GiB checkpoint cost ≤5% after optimisation (10-run medians); 64 MiB sc007 reported alongside with its spread (FR-812, FR-803).
- **SC-8.4**: SC-002 bound re-proven after optimisation; kill-mid-download = zero re-downloaded bytes; no-fsync variant still fails the bound (FR-809–FR-811).
- **SC-8.5**: 2.0 spike table complete — six questions measured on Android 14/15/16 with evidence (FR-813).
- **SC-8.6**: All 27 carried on-device rows DONE with evidence or OPEN with a named blocker (FR-814).
- **SC-8.7**: Device chaos suite green — no data loss, bounded recovery, matching hash in every scenario; corrupt-DB rebuild + Safe Mode proven on device (FR-815–FR-817).
- **SC-8.8**: Perf budgets MEASURED on the reference device (cold start, jank, install size, idle memory, 1 GiB wall time, 4-parallel wall time); `perf-budgets.md` has no TBD row left without a reason (FR-818, FR-819).
- **SC-8.9**: Permissions audit + Data safety + privacy policy + listing/IP review all pass with the pack attached (FR-820–FR-824).
- **SC-8.10**: Signed release AAB builds, installs, and runs end-to-end on the reference device; versioning scheme applied; R8 mapping retained (FR-825–FR-828).
- **SC-8.11**: Changelog + staged rollout + 99.0% stop threshold + Safe Mode/diagnostics pre-verified (FR-829–FR-831, FR-833); crash reporting live from the first beta (FR-832).
- **SC-8.12**: Readiness checklist fully green with evidence per item (FR-834, FR-835).
- **SC-8.13**: 16 KB alignment + emulator smoke, edge-to-edge + predictive back, boot/restart, SD/SAF + FileProvider, per-app language, flag separation — each verified on the release build (FR-836–FR-841).

### Phase 9

- **SC-9.1**: Gate record complete — licenses, pin resolved from the declared repo, 16 KB verified, spike torrent completed on a real device, size delta recorded, route decided with reasons (FR-901–FR-906).
- **SC-9.2**: Magnet / `.torrent` / URL intake → same list/queues/scheduler/states/publish as HTTP; pause/resume re-downloads zero pieces (FR-907, FR-908, FR-910, FR-911).
- **SC-9.3**: File selection — subset downloads only selected files; selection survives restart (FR-909).
- **SC-9.4**: One global cap binds HTTP + torrent within ±10%; torrent keeps its guaranteed share under HTTP saturation; arbiter follows HTTP changes within ~1 s; bypass lifts both (FR-913–FR-915).
- **SC-9.5**: Peers/trackers/piece map shown from the session; peerless state stated plainly (FR-916).
- **SC-9.6**: Seeding OFF by default (zero upload traffic); ratio/time caps stop seeding; metered stop; no auto-start after reboot (FR-917, FR-918).
- **SC-9.7**: Wi-Fi-only default — torrent waits in `WAITING_NETWORK` on mobile data and downloads nothing, including metadata fetch (FR-919).
- **SC-9.8**: Flag OFF → clear not-supported state, no libtorrent session; flag ON → full flow (FR-920). Release ABIs + size delta recorded (FR-921).
- **SC-9.9**: Remote/MCP accepts magnet/.torrent after Phase 9 (FR-912).
