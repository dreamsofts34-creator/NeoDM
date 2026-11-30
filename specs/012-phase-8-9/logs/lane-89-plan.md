# Lane 8–9 Plan — Phase 8 Hardening + Phase 9 Torrent (PREP, read-only)

**Date:** 2026-11-28 ~07:35 PKT | **Lane:** Phase 8–9 PREP (read-only — no code, no builds, no tests, no spec edits)
**Spec:** `specs/012-phase-8-9/` (22 stories, 62 FRs, 22 SCs, 80 tasks T001–T080)
**Tree state at prep time:** Phase 3+4 verification gate STILL RUNNING and FAILING — fix-round units `BUILD FAILED`, 56 FAILED lines (`specs/009-phase-3-ui/logs/gate-fixround-units.log`); fix-round harness running, no result; no `specs/009-phase-3-ui/proof.md` yet. Tasks ticked: 009: 82/112, 010: 37/152, 011: 0/100. Phase 5 (010 T097–T152) and Phases 6–7 (011) have NOT started.

## 0. Order correction — the brief's order is NOT the binding order

My brief listed the chunk order as "8.1 measurement first, 8.2 gate, 8.3, 8.4 versioning, then the 9.1 gate, then 9.2". **That order contradicts the spec and must NOT be followed.** The binding order is in `tasks.md` (header, "Execution order rule (binding)") and `plan.md` ("Implementation phases"):

**8.1 (measure → optimise → verdict) → 8.4 (release config) → 8.3 (Play pack) → 8.5 (readiness) → 8.2 (on-device gate, LAST in Phase 8) → 9.1 (decision gate, HARD STOP) → 9.2 (torrent engine).**

8.4/8.3/8.5 run in parallel with 8.1 (different files). 8.2 runs last because it judges the release build from 8.4. 9.2 does not start until T049–T054 all pass. The chunk order in §1 follows the binding order, not the brief's.

## 1. Chunk order (80 tasks, dependencies)

| Chunk | Tasks | Stories | Depends on / notes |
|---|---|---|---|
| 0 — Setup | T001–T006 | — | **BLOCKED until the Phase 3+4 gate is green + proof written.** T001 baseline-green must be measured in the post-gate tree; a red gate means T001 fails and nothing starts. Re-grep all checkpoint sites (G2). |
| 1 — 8.1 measure | T007–T010 | US-8.1 | Chunk 0. NO checkpoint code change yet. 1 GiB methodology + microbenchmark. Harness flag verified (G4). |
| 2 — 8.1 optimise | T011–T015 | US-8.2 | Chunk 1. Candidates ONE AT A TIME, each A/B-measured at 1 GiB, keep-or-revert: (a) batched Room commit T012 → (b) coalesced fsync T013 → (c) no-op skip T014. T015 forbidden-moves guard. Shared file: `EngineImpl.kt` — sequential within the chunk. |
| 3 — 8.1 verdict | T016–T020 | US-8.3 | Chunk 2. Bound re-proof (SC-002 + kill + no-fsync tripwire) after every kept candidate; verdict doc T017; T019 records the `perf-budgets.md` NON-change. **If 1 GiB cost is still >5% after all three candidates, the verdict says so plainly and names the next candidate — the bar is never claimed met on hope.** |
| 4 — 8.4 release config | T021–T029 | US-8.10–8.12 | Parallel with chunks 1–3 (different files: build-logic + `:app`). **T022 signing needs the owner-held release key (OQ-3). T029 MCP-SDK pin review is BLOCKED on Phase 7 — the MCP SDK is not in the catalog yet (G5); record N/A with reason if Phase 7 hasn't landed it.** |
| 5 — 8.3 Play pack + 8.5 readiness | T030–T042 | US-8.8, 8.9, 8.13, 8.14 | Parallel with chunks 1–4 (docs + release-build checks). T028 Play vitals needs the Play account decision (OQ-1). T032 privacy policy needs the real privacy-policy URL (OQ-4). T041 locale premise is stale (G6). T037 16 KB check needs the release AAB from chunk 4. |
| 6 — 8.2 on-device gate | T043–T048 | US-8.4–8.7 | **LAST in Phase 8.** Needs the release build from chunk 4 + real phones. Spike (6) + 27 carried rows + device chaos + `:macrobenchmark:connectedCheck` on the reference device. If no phone is available, rows stay OPEN with the blocker named (FR-814) — the release does not ship on unmeasured rows. |
| 7 — 9.1 decision gate | T049–T054 | US-9.1 | **HARD STOP — see §4.** Docs + verification only, NO torrent code. Needs a real device + FrostWire repo reachability check FIRST (risk R3). 9.2 does not start until T049–T054 all pass. |
| 8 — 9.2 foundation | T055–T058, T075, T056 | US-9.2, US-9.8 | After chunk 7 PASS only. **T075 (six EngineSettings keys) FIRST** — T059 and T066 depend on the keys. Migration is **v4→v5, NOT v3→v4** (G1); T056 adds v4→v5 migration-test legs (the v3→v4 legs already exist, G7). T058 wires `TorrentEngine` + registers the `ModuleDescriptor` (T076 lives in chunk 11 — the descriptor registration is part of the wiring; keep T076's file with chunk 11 and the registration call here). |
| 9 — 9.2 intake/session/publish | T059–T062 | US-9.2 | Chunk 8. T062 (remote/MCP intake) depends on Phase 7's remote contract (G9) — re-verify the "not supported" path exists in the form the spec assumes; if Phase 7 reshaped it, T062 adapts, it does not invent a contract. |
| 10 — 9.2 selection + arbiter + detail | T063–T069 | US-9.3, 9.4, 9.5 | Chunk 8. T066 arbiter handover in `SpeedLimiter.kt` (shared file — sequential). T067 DELETES `TorrentPlaceholderTest` (mandatory, G15). T065/T066 depend on the `torrent_min_guaranteed_bps` key from T075 (chunk 8). |
| 11 — 9.2 seeding / Wi-Fi / flag | T070–T077 | US-9.6, 9.7, 9.8 | Chunk 8 (T073/T075 ordering: keys first). T076 `TorrentModuleDescriptor` (`safeModeEligible = false`). T077 ABI filter + AAB size delta into `logs/torrent-gate.md`. |
| 12 — Gate readiness | T078–T080 | — | Last. T078 must reconcile the quickstart/suite naming mismatch (G8). T079 test inventory, T080 handoffs (incl. the unowned Settings-UI follow-up, §5). |

**Shared-file serialization (from tasks.md, verified real):** `EngineImpl.kt` (chunk 2 checkpoint wiring + chunk 9/10 promotion interplay — one writer at a time); `DownloadEntity.kt` + `Migrations.kt` (one migration, sequential by design); `EngineSettings.kt` (chunk 8 keys — one writer); `SpeedLimiter.kt` (chunk 10 arbiter handover — one writer). The 8.1/8.4/8.3/8.5 parallel chunks touch disjoint files; the only cross-chunk shared files are the four above, all inside chunks 2/8/10.

## 2. Grounding — spec assumption vs tree reality

Every line below was verified by reading the tree on 2026-11-28 (read-only greps/reads). "CONFIRMED" means the spec's premise holds; "STALE" means the implement lane must read the corrected value, not the spec's.

### G1 — STALE (biggest finding): the v3→v4 migration already happened in Phase 3

- Spec/plan/data-model/tasks (T057, T056, data-model §1/§3) all say: "one Room migration v3→v4, schema `4.json`".
- Tree: `core-data/.../NeoDMDatabase.kt:63` → `version = 4`; `Migrations.kt:86` → `MIGRATION_3_4` exists; `core-data/schemas/.../4.json` exists (identity hash `46789456e38eee0fb72e18b2510528a9`, landed by Phase 3 lane 4A).
- **Consequence:** the 9.2 migration is **`Migration(4, 5)`, schema `5.json`, database version 5.** T056/T057 must be read as v4→v5. A second, independent collision: **spec 011 (Phases 6–7) also assumes a v3→v4 migration** (`hash_index`, `paired_devices`, `audit_log`). Whoever lands first — 6–7 or 9.2 — takes v5; the other takes v6. **Sequencing rule for GO:** check the live Room version first; if 011 already landed v5, 9.2 becomes v5→v6. Never write two migrations with the same (from, to) pair. The `MigrationTest` must gain legs for the ACTUAL version pair, not the spec's.
- `DownloadEntity.kt` has NO torrent columns today (verified by grep) — the seven columns in data-model §1.1 are genuinely new. `wifiOnly` (`:68`, default false) and `allowMetered` (`:76`, nullable) match data-model §1.1's "existing columns" list.

### G2 — STALE: all cited checkpoint line numbers have moved

Phase 3/4 edits grew `EngineImpl.kt` by ~500–700 lines. Re-grepped 2026-11-28:

| Site | Spec cites | Tree today |
|---|---|---|
| `checkpointSegment` | `EngineImpl.kt:3452` | `:4029` |
| read-loop tick sites | `:3185`, `:4613` | `:3761`, `:5219` |
| `CHECKPOINT_BYTES = 4 MiB` | `:5198` | `:5918` |
| `writerFactory(partFile)` | `:2242`, `:4373` | field at `:224`; uses at `:2779`, `:4978` |
| `SegmentWriter.force()` | `SegmentWriter.kt:68` | CONFIRMED `:68` (`core-engine/.../SegmentWriter.kt`) |
| `PRAGMA synchronous = FULL` | `DataModule.kt:41-43` | comment block `:38-42`; `execSQL` at `:49`; callback registered `:71` |

T005 anticipates this ("line numbers move; the record is a starting point"). **At GO, T005 re-greps every site before any edit; no edit cites the spec's numbers.**

### G3 — CONFIRMED: `Transport` / `TransferKind` locations and values

- `core-data/.../DownloadStatus.kt:27` — `TransferKind` has `TORRENT` (`:30`). `DownloadStatus.kt:34` — `Transport` is `HTTP, FTP, FTPS` only. T057's path (`core-data/.../DownloadStatus.kt`) is correct; `TORRENT` is genuinely a new enum value. (Note: spec 008's "shared types in `:core-runtime`" phrasing is NOT where `Transport` lives — it lives in `:core-data`. Do not move it.)

### G4 — CONFIRMED: `--file-size 1GiB` parses, no harness change

- `harness/.../HarnessConfig.kt: parseBytes` — doc line: "Parses `10485760`, `10MiB`, `256KiB`, `1GiB` (also `KB`/`MB`/`GB` decimal)"; `GIB` → 1024³. T002/T009's assumption holds.
- Caveat for T002: the harness serves deterministic bytes on demand (`DeterministicBytes`), so the "1 GiB disk requirement" is likely moot — verify at GO whether anything materialises 1 GiB on disk; if not, record "no disk materialisation" instead of inventing a disk number. The time requirement (20 runs × 1 GiB at localhost speed) is real and belongs in `logs/baseline.md`.

### G5 — STALE: T029 (MCP-SDK pin review) has nothing to review yet

- `gradle/libs.versions.toml` contains NO `mcp` entry (grep, 2026-11-28). Phase 7 (spec 011, 0/100 tasks) has not landed the MCP SDK.
- **Consequence:** T029 cannot run until Phase 7 lands the pin. At 8.4 time, either Phase 7 has landed (review it) or T029 records "N/A — no MCP SDK in the catalog yet; review deferred to the first release after Phase 7" with the reason. Never write a fake review of a pin that does not exist.

### G6 — STALE: T041's Urdu/English/Arabic premise does not match the tree

- `app/src/main/AndroidManifest.xml:48` has `android:localeConfig="@xml/locales_config"` (exists — the config is real).
- But `app/src/main/res/xml/locales_config.xml` lists ONLY `en`, with the comment: "Phase 3.13 (T087, FR-3.13-02): per-app language config. Shipped copy is professional English only — no Urdu/Arabic translations in this spec; the config exists so a locale can be added later without a manifest change."
- **Consequence:** T041 verifies that `en` is honoured; Urdu/Arabic are NOT shipped and are NOT this spec's to invent (translations are a separate owner decision). T041 records "only `en` configured; Urdu/Arabic need a translation decision" — it does not claim three locales work.

### G7 — STALE: T056's "add migration test v3→v4" — the legs already exist

- `core-data/.../MigrationTest.kt:127` and `:239` already register/use `MIGRATION_3_4` (v3→v4 legs from Phase 3).
- **Consequence:** T056 adds **v4→v5 legs** (per G1): existing rows intact, torrent columns default correctly, `torrent_files` FK cascade, schema `5.json` matches. Do not duplicate the v3→v4 legs.

### G8 — MISMATCH: quickstart §2 vs tasks.md on the arbiter test

- Quickstart §2 (SC-9.4) names **`ArbiterHarnessTest`** (HTTP + torrent load under one cap).
- Tasks.md T065 writes **`ArbiterTest.kt`** in `:core-runtime` tests — a unit test against a fake HTTP rate + fake torrent load (grep-backed "no second bucket" leg).
- The harness cannot serve BitTorrent (research Decision 9.2-5), so a literal harness arbiter test would need a simulated torrent load — which is what T065 already is, minus the harness. **T078 (quickstart completeness) must reconcile this:** either rename the quickstart entry to `ArbiterTest` + device legs, or define what a harness arbiter test would actually load. Do not let the gate look for a suite that was never written.

### G9 — DEPENDENCY: T062 (remote/MCP intake) depends on Phase 7's remote contract

- Phase 7 (011) is 0/100. The spec assumes a Phase 7 "not supported" path for magnet/.torrent that T062 updates. If Phase 7 reshaped the remote contract (or hasn't built it yet when 9.2 runs), T062 adapts to the real contract — it does not invent one. Re-verify the remote contract's shape at GO.

### G10 — CONFIRMED: the six torrent EngineSettings keys are green-field

- `EngineSettings.kt` (74 `val` entries) contains NO `torrent_*` key (grep, 2026-11-28). T075 adds `torrent_enabled` (false), `torrent_wifi_only_global` (true), `torrent_seed_enabled` (false), `torrent_seed_ratio_limit` (1.0), `torrent_seed_time_limit_min` (60), `torrent_min_guaranteed_bps` (65536) with no collisions. Note: T075's keys are the DATASTORE keys; the Settings UI that writes them is NOT in the 80 tasks (see §5).

### G11 — CONFIRMED: the arbiter handover point is real

- `core-network/.../SpeedLimiter.kt:30` class; `:35` `globalBucket = TokenBucket(0)`; `:36` per-download buckets; full-speed-when-away bypass documented `:22-23` and `:67-69` (live `fullSpeedWhenAway` read, `:33`). `specs/008/logs/phase9-arbiter-handoff.md` exists. The T066 handover (global bucket → arbiter, or replacement) has a concrete seam to cut.

### G12 — CONFIRMED: perf / macrobenchmark / 8.2 inputs all exist

- `perf-budgets.md`: every row TARGET (cold start ≤ ~1.5 s, jank < ~5%, install size + idle memory TBD); measurements table all OPEN. `:macrobenchmark` has `StartupBenchmark`, `DownloadBenchmark`, `BaselineProfileGenerator`, `BenchmarkConfig`; `scripts/perf/check_budgets.py` + `.github/workflows/perf.yml` (file only) exist. `specs/008/logs/open-on-device-rows.md` has exactly **27 data rows** (verified by count). Spike table: six questions, all OPEN. `specs/008/logs/spike-2-0-results-table.md` exists.
- Note: `perf-budgets.md`'s header contains the Roman-Urdu word "shuruaati" ("shuruaati targets") — a doc-language inconsistency, not a functional issue; leave it, do not rewrite docs for style.

### G13 — CONFIRMED: 8.3/8.4 baseline facts

- `settings.gradle.kts:9` `RepositoriesMode.FAIL_ON_PROJECT_REPOS`; repos are only `google()` + `mavenCentral()` (`:3-4`, `:11-12`). No jlibtorrent/libtorrent string in any `.kts`/`.toml`/`.kt` outside specs/research (grep) — T004's expected result holds.
- `build-logic/.../neodm.android.application.gradle.kts:32,34` — `versionCode = 1`, `versionName = "0.1.0-alpha"` (placeholder, confirmed). No `signingConfigs`, no release `buildTypes`, no `isMinifyEnabled`/R8 config in the file (grep) — T022–T024 are green-field.
- `MANAGE_EXTERNAL_STORAGE` / AccessibilityService absent from the app + browser manifests (grep) — T030's audit starts from a clean baseline. `ForbiddenPermissionsTest` exists at `app/src/test/.../execution/ForbiddenPermissionsTest.kt` — T030's "extend the pattern" reference is real.
- `:feature-torrent` is still the empty placeholder: only `AndroidManifest.xml` + `TorrentPlaceholderTest.kt`. `settings.gradle.kts:25,33` includes `:feature-torrent` and `:macrobenchmark`.

### G14 — CONFIRMED: the 2.3 / Phase 2 inputs the spec cites

- `specs/006-phase-2-3-crash-safe-recovery/proof.md` §7 (sc007 ~13–25% baseline, 5% bar stays) and `specs/008-phase-2-5-to-2-13-combined/proof.md` §12 (portal-transfer resume stall = real defect, fix before Alpha; presence-flip known-open) both exist. The portal stall is NOT in the 80 tasks — it is a Phase 2 follow-up owned outside this spec (see §5); 8.1's kill/re-proof suites (T016/T018) will exercise the same resume path and may surface it again — if they do, it is reported as the known defect, not silently fixed inside 8.1.

### G15 — CONFIRMED: `TorrentPlaceholderTest` MUST be deleted by T067

- The test scans the classpath and asserts no `.class` exists under `com/dreamsofts/neodm/torrent` except itself. The moment T058 adds production classes, this test fails by construction. T067's delete is mandatory, not cleanup.

## 3. Dependencies on the Phase 3+4 gate, Phase 5, and Phases 6–7

| Dependency | Needed by | State at prep (2026-11-28 ~07:35 PKT) | Re-verify at GO |
|---|---|---|---|
| Phase 3+4 gate green + proof | Chunk 0 (T001 baseline) — everything | Gate FAILING: fix-round units `BUILD FAILED` (56 FAILED lines); fix-round harness running; no proof.md. 009: 82/112, 010: 37/152. | Gate proof exists + green; `EngineImpl.kt` line numbers re-grepped (G2); T030/T032 appends + drag-reorder UI status from the gate (lane B's open items) — if the gate left them open, they are gate debt, not 8–9 work. |
| Phase 5 (Extractor, 010 T097–T152) | Nothing in 8–9 directly | Not started (inside 010's 115 unchecked). | None for 8–9, EXCEPT the release train order: Phases 5–7 build before 8–9 per the train. If Phase 5 slips, 8.2's browser web-compat gate (4.11, owned by spec 010) may be unproven when 8.2 runs — T035's checklist must record it as OPEN, not assume it. |
| Phase 6–7 (011, 100 tasks) | T029 (MCP-SDK pin, G5); T062 (remote contract, G9); FR-820's `specialUse` FGS declaration (D7-7: specialUse is a Phase 7 follow-up) | 0/100, not started. MCP SDK absent from the catalog. | At GO: is the MCP SDK pinned? Is the remote contract's "not supported" path in the assumed shape? Is `specialUse` declared or deferred? Each "no" becomes a recorded open item in the affected task, never a silent assumption. |
| Owner's device (phones) | Chunk 6 (8.2: spike + 27 rows + chaos + perf); chunk 7 (9.1 spike torrent) | Owner rule: he tests on his device after the full plan is built; no intermediate APKs. No reference device is in hand on this VM. | At GO: which phone(s), which Android versions, and WHEN the owner runs them. If the owner is the only phone, chunks 6–7 schedule around him — they cannot be "done" by harness evidence. |
| FrostWire repo reachability | Chunk 7 (9.1: pin resolution) | UNVERIFIED from this environment (proxy + truststore). | At 9.1 GO, FIRST check `https://dl.frostwire.com/maven` resolves through the sandbox proxy/truststore. If unreachable, T050 is blocked and the blocker is named — the pin is never guessed from a web snippet. |

## 4. The 9.1 gate as a hard stop (T049–T054, ALL must pass)

No 9.2 code — not a file, not a dependency, not a stub — ships until every item below is PASS and recorded in `logs/torrent-gate.md`.

| Task | What must be verified | How (evidence) | FAIL means |
|---|---|---|---|
| T049 license | jlibtorrent MIT + libtorrent BSD-3, read from the RESOLVED artifacts (not the README snippet); attribution text that ships in the app | License texts copied from the resolved AAR/JAR into `logs/torrent-gate.md` | Any GPL component found → gate FAILS outright, 9.2 never starts |
| T050 repo + pin | FrostWire repo declared CENTRALLY in `settings.gradle.kts` `dependencyResolutionManagement`, content-filtered to `com.frostwire` (FAIL_ON_PROJECT_REPOS forbids per-project repos); the exact pin RESOLVED from the repo at gate time | Pin + repo declaration + resolution output in `logs/torrent-gate.md` | Pin candidates are **2.0.12.9 (RC_2_0)** / **2.1.2.1 (RC_2_1)** — the gate picks the one that EXISTS in the repo then; if neither exists, the gate picks the newest verified version and records it; if the repo is unreachable, the gate is BLOCKED (not failed — named blocker, retry later) |
| T051 16 KB | The pinned artifact's 64-bit `.so` files are 16 KB-aligned | APK Analyzer alignment output + 16 KB emulator smoke test in `logs/torrent-gate.md` | Misaligned `.so` → gate FAILS (Play G-32: non-compliant updates cannot ship after 1 Feb 2027) |
| T052 spike | ONE real torrent downloads on a REAL device with matching piece hashes; AAB size delta recorded | Torrent used (public-domain only — Linux ISO or the project's own test torrent, never copyrighted content), device, hash match, size delta in `logs/torrent-gate.md` | No completing torrent → gate FAILS (or DEFER per the route record, T054) |
| T053 crash containment | A native crash during the spike is CONTAINED to the torrent session (app process survives) — or the containment gap is recorded as a gate failure | Triggered crash + process-survival evidence; if a crash cannot be triggered, the containment TEST that proves it (a design description is NOT proof) | Uncontained crash → gate FAILS |
| T054 route record | Written decision: chosen route (JNI/libtorrent) + why the others were rejected (Rust core: second toolchain, breaks "all Kotlin"; defer: only if the spike fails) | Decision text in `logs/torrent-gate.md` | **Gate verdict: PASS opens 9.2; FAIL stops torrent work and the failure reason is recorded for the owner.** A FAIL does NOT block Phase 8 or the v1 release — torrent is v2. |

**Gate-order note:** T049/T050/T051 are parallelisable (docs + resolution + analysis); T052/T053 need the spike build + a device; T054 is last (it writes the verdict). Do not start T052 before T050 resolves a pin — there is no spike build without an artifact.

## 5. Gaps the 80 tasks do NOT cover (record, do not silently absorb)

1. **Settings UI for the six torrent keys (T075) is unowned.** T075 adds the DataStore keys; the spec's handoff (T080) says "Phase 9 → Phase 3 torrent UI surfacing (Settings toggles for the six new keys…)". Phase 3 is already implemented — so the toggles are a follow-up outside the 80 tasks. Without them the flags are unwritable in-app (defaults apply: torrent OFF, Wi-Fi-only ON, seeding OFF). **At GO, track this as an explicit follow-up (owner: whoever owns Phase 3 follow-ups); do not invent the screens inside 9.2's tasks.**
2. **Portal-transfer resume stall (Phase 2 follow-up, proof §12) is not in the 80 tasks.** It must be fixed before Alpha. 8.1's re-proof suites (T016/T018) exercise the same resume path — if the stall reproduces there, report it as the known defect; do not silently fix it inside 8.1 (different ownership, different proof).
3. **Drag-reorder UI + priority scheme (lane B/C open items from the Phase 3+4 gate)** are not 8–9 work. If the gate leaves them open, they stay gate debt.
4. **T080's "browser web-compat gate 4.11 is owned by the Phase 4 spec — 8.2 requires its pass, it does not run it."** If 4.11 hasn't passed when chunk 6 runs, T035 records it OPEN; 8.2 does not re-run Phase 4's gate.
5. **The 24-hour deadline (≈19:57 PKT 2026-11-28) is already tight** — the Phase 3+4 gate is still red at prep time and Phases 5, 6–7, 8–9 are all unbuilt. This plan does not re-plan the deadline; it states the dependency plainly so the parent can sequence Phases 5–7 and 8–9 against it.

## 6. Open questions that genuinely need the owner (do NOT decide)

| # | Question | Why the owner | Blocks |
|---|---|---|---|
| OQ-1 | **Play account type — personal vs organization** (open since 2026-11-26, "baad ma dekh len ge") | Needed before the Alpha/0.5 14-day closed-test clock; decides the account the beta track, Play vitals (T028), and signing identity live under | T028, T025–T027 (rollout), the Alpha gate itself |
| OQ-2 | **Direct-APK / F-Droid channel** — wanted or not? | Plan §8.1 calls it optional; the Alpha gate decides. Affects signing/distribution work, not the build | Alpha gate decision; nothing in the 80 tasks builds it either way |
| OQ-3 | **Release signing key — where does it live, who holds it, rotation?** | T022 needs the key from the environment/CI secret, NEVER in the repo. The key must exist before the first signed release build; its custody is the owner's call | T022, T024 (release build), chunk 6 (8.2 judges the signed build) |
| OQ-4 | **Real privacy-policy URL** (replaces `https://dreamsofts.example/privacy`) | Lane C (Phase 3) recorded the placeholder in `OnboardingHost.kt` as an open owner question. T032's policy + the in-app note must use the real URL | T032, T031 (Data safety review) |
| OQ-5 | **9.1 gate FAIL → defer torrent, or retry?** | T054's verdict. A FAIL stops 9.2; whether torrent is deferred to a later release or retried with a different pin/route is the owner's call, not the gate's | Chunk 8+ (9.2) — only if the gate fails |
| OQ-6 | **Reference-device / owner-phone availability for chunks 6–7** | 8.2 + 9.1 need real phones (spike, 27 rows, chaos, perf, spike torrent). If the owner's phone is the only device, the schedule is his | Chunks 6–7 (T043–T054) |

## 7. Risks

- **R1 — 1 GiB measurement is still noisy on the shared cell.** Mitigation: 10-run medians + spread; the microbenchmark attributes cost independently; the reference-device measurement is the second opinion. If the spread swallows the candidate effect, the candidate is REVERTED (not kept "in case").
- **R2 — The 5% bar may not be met even after all three candidates.** Then T017 says so plainly and names the next candidate. The bar is a target, not a promise — a missed bar is a verdict, not a failure to report.
- **R3 — FrostWire repo unreachable from this environment (proxy/truststore).** Mitigation: check reachability FIRST at 9.1 GO (§3). Never guess the pin from a web snippet.
- **R4 — Pin gone at gate time.** Mitigation: T050 picks the newest verified version and records it. The pin is a gate output, not a spec input.
- **R5 — Native crash uncontained (T053).** Mitigation: containment is a gate criterion; a fail stops 9.2. Do not "contain" it in prose.
- **R6 — Migration collision with spec 011 (G1).** Mitigation: sequencing rule in §2/G1 — check the live Room version at GO; the later migration takes the next version number.
- **R7 — No phone for chunks 6–7.** Mitigation: rows stay OPEN with the blocker named; the release does not ship on unmeasured rows.
- **R8 — Phase 3+4 gate still red.** Mitigation: chunk 0 (T001) blocks everything until the gate is green + proof written. Do not start 8.1 measurement on a red baseline — the numbers would be uninterpretable.
- **R9 — Presence-flip / SpeedLimiter known-opens (Phase 2 follow-up) resurface in 8.1/9.2.** The arbiter (T066) touches the same bypass/burst path. If the arbiter work reproduces the presence-flip, report it as the known-open defect with its history — do not re-litigate it inside 9.2.

## 8. Re-verify at GO (checklist, before chunk 0 starts)

1. Phase 3+4 gate proof exists + green; 009/010 task counts; gate's open items (T030/T032, drag-reorder, priority scheme) dispositioned.
2. Live Room version (`NeoDMDatabase.kt`) + whether spec 011 landed a migration first (G1 sequencing).
3. Re-grep every checkpoint site (G2) — line numbers WILL have moved again.
4. FrostWire repo reachability from the sandbox (only needed before chunk 7, but check early — it decides whether 9.1 can even start).
5. MCP SDK in the catalog? Remote contract shape? `specialUse` FGS decision? (Phase 7 state — G5/G9.)
6. `locales_config.xml` contents (G6) + the real privacy-policy URL (OQ-4) + Play account type (OQ-1) + signing-key custody (OQ-3).
7. `logs/` write location: this spec's logs live under `specs/012-phase-8-9/logs/` (never `/tmp`); schema JSONs (`5.json` or `6.json` per G1) copied into the real tree immediately after generation (rsync `--delete` wipes them from the sandbox copy).
8. Quickstart §2 vs tasks.md arbiter-test mismatch (G8) — decided at T078, but the implement lane should know before writing T065.

## 9. Top findings (for the parent)

1. **The v3→v4 migration is already done (Phase 3) — the 9.2 migration must be v4→v5, and spec 011 wants the same v3→v4 slot.** Sequencing rule in §2/G1; check the live Room version at GO.
2. **All cited checkpoint line numbers are stale** (EngineImpl grew ~500–700 lines in Phases 3/4); T005 must re-grep at GO. `SegmentWriter.force()` (:68) and the PRAGMA setup are confirmed.
3. **T029 (MCP-SDK pin review) and T062 (remote intake) are blocked on Phase 7, which is 0/100 and has no MCP SDK in the catalog** — they record N/A/adapt, never a fake review or an invented contract. Plus: the Settings UI for the six torrent keys is unowned by the 80 tasks, and the privacy-policy URL + Play account type + signing-key custody are genuine owner questions (OQ-1/3/4).
