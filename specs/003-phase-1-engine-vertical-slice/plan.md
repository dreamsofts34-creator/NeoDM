# Implementation Plan: Phase 1 — Core Engine Vertical Slice

**Branch**: `003-phase-1-engine-vertical-slice` | **Date**: 2026-11-26 |
**Spec**: `specs/003-phase-1-engine-vertical-slice/spec.md`

**Input**: Feature specification from
`/specs/003-phase-1-engine-vertical-slice/spec.md` — plan.md Phase 1
(§1.1–§1.6) + NIA Sprint 1 reliability behaviours (FR-029–FR-038).

## Summary

Build the first provable vertical slice of NeoDM: probe a URL (GET
Range 0-0 first, never trust HEAD alone) → store the download in Room
(single source of truth) → download it through **one** HTTP/1.1
connection into an app-private `.part` file (space preflight +
reservation, fsync-before-commit durability) → pause/resume with
strong-ETag/`If-Range` safe resume (restart, never splice) → verify +
publish into the public `Download/` folder in a single pass (streaming
SHA-256 while copying to a pending MediaStore entry) → report health
on a `:core-runtime` skeleton that only observes. Retry follows a
classified taxonomy (Retry-After honoured on 429/503 capped at 300 s,
exponential backoff 2 s → 60 s ±25% jitter, max 5 attempts/episode,
never-retry client errors fail at once). No user-facing screens —
only a debug download trigger and a debug Health screen, hosted in a
minimal dataSync foreground service. Phase 2 does not open until the
proof report (1.5) passes parent review.

## Technical Context

**Language/Version**: Kotlin 2.4.21, AGP 9.5.3, KSP 2.3.12 (all pinned
in `gradle/libs.versions.toml`; KSP 2.3.12 officially supports KGP
2.3.20–2.4.x — research Decision 14, no version changes in this phase)

**Primary Dependencies**: OkHttp 5.4.0 (two clients — download
HTTP/1.1-only, probe default protocols), Room 2.8.5, Hilt 2.60.1,
Coroutines/Flow 1.11.0, Navigation-Compose 2.10.2 (debug screens only).
**Zero new dependencies** (research Decision 18).

**Storage**: Room database, schema v1 (first real schema, `exportSchema
= true`, no migration) — tables `downloads`, `segments`, `heal_log`
(see `data-model.md`). App-private `.part` files; public publish via
MediaStore `Download/` (`IS_PENDING` pattern, API 29+). No sidecar
state file (FR-014).

**Testing**: JUnit 4 unit tests (pure-Kotlin logic: probe parsing,
sanitizer, state machine, taxonomy, retry math), Room + state-machine
tests, ArchUnit boundary tests, and the Phase 0.4 fault-injection
harness (`:harness`, 21 scenarios) as the verification instrument —
see `quickstart.md` for the full matrix and `research.md` Decision 19
for the scenario → requirement map. On-device checks on a real phone
(SC-001/SC-002, 1 GiB benchmark). **Delta testing only**: run the
suites the tasks name; never re-run unchanged suites.

**Target Platform**: Android only, minSdk 29, targetSdk 36, compileSdk
36 (constitution I). No iOS/desktop/web. Cleartext HTTP already
permitted (`network_security_config.xml`, Phase 0).

**Project Type**: Android native app (modular: `:app`, `:core-engine`,
`:core-data`, `:core-network`, `:core-runtime` + placeholders). Phase 1 touches `:core-network`, `:core-data`,
`:core-engine`, `:core-runtime`, `:app` (debug UI + FGS + Hilt wiring).
`:feature-downloads` exists in the Phase 0 module map as a placeholder
only and is **out of scope for Phase 1** — no task touches it, and the
download UI it will eventually own is replaced in this phase by the two
debug screens in `:app` (FR-042/FR-043).

**Performance Goals**: single connection, one read pass for
verify+publish (no extra verify pass); DB checkpoints throttled
(LOW 3 s / MID 2 s / HIGH 1–2 s, batched, never per buffer);
progress events conflated to checkpoint cadence; pooled buffers on
the hot path; process-kill costs 0 re-downloaded bytes, power-loss at
most one checkpoint interval.

**Constraints**: single stream only (multi-connection is Phase 2);
no NIA adaptive intelligence (only Sprint 1 reliability, FR-029–
FR-038); no browser/extractor/torrent/MCP/automation (FR-046);
WAITING_NETWORK / WAITING_LIMIT / REFRESHING_LINK exist in schema +
transition table but are **dormant** (never entered); TLS failures
fail with a clear reason (no prompt UI exists yet); no
`MANAGE_EXTERNAL_STORAGE`; secrets: none in this phase.

**Scale/Scope**: one file end-to-end (100 MB+ proof, 1 GiB benchmark);
one segment per download; one engine; one foreground service.
6 micro-phases (1.1–1.6) + proof gate (1.5).

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-checked after Phase 1 design.*

| Principle | Verdict | How this plan honours it |
|---|---|---|
| I. Android-only, native Kotlin | ✅ Pass | Kotlin + Compose + Room + OkHttp + Hilt; minSdk 29 / targetSdk 36; official Compose Navigation for debug screens; Material 3 + project tokens |
| II. Clean-room, 100% own code | ✅ Pass | Zero new dependencies ⇒ zero new license checks; no Mister code/text; no YouTube/NewPipe/yt-dlp anywhere |
| III. Research first, never guess | ✅ Pass | `research.md` — 19 decisions, each sourced (OkHttp 5.4.0 changelog + source, Android StorageManager/MediaStore docs, RFC 9110 §13.1.5, KSP compat docs, harness scenario list). Open items listed, not hidden |
| IV. Preview design is the law | ✅ Pass | Debug screens use existing `NeoDMTheme` + `design-tokens.md` (cream/ink/`#F2501B`, Geist, 8-segment progress); no reskin, no new UI library |
| V. Modular architecture | ✅ Pass | Module map respected; engine never imports UI; `:core-network` never writes DB; `:core-data` never does network; ArchUnit test enforces boundaries. New interfaces (`DownloadEngine`, `ProbeClient`, `LinkRefresher`, `ExecutionHost`) are the module seams |
| VI. Engine truth | ✅ Pass | Probe GET Range 0-0 first; Room single source of truth; fsync-before-commit; HTTP/1.1 download client; statuses only from the engine; crash-safe resume bounds as specified |
| VII. Low-end first | ✅ Pass | DeviceProfile tiers from day one (checkpoint cadence by tier); single connection; throttled DB/UI; no per-buffer writes |
| VIII. Self-heal from day one | ✅ Pass | `:core-runtime` skeleton now (descriptor registry, HealthBus, HealLog, debug-only FaultInjector); observe-only per FR-041 — Supervisor/Doctor/Safe Mode are Phase 2.12, not smuggled in |
| IX. Privacy and Play compliance | ✅ Pass | No storage permission (MediaStore insert, API 29+); no `MANAGE_EXTERNAL_STORAGE`; no secrets in this phase; FGS dataSync declared with justification; no clipboard/background tricks |
| X. Verify before delivery | ✅ Pass | Every SC maps to a harness test, unit test, or on-device check in `quickstart.md`; proof report (1.5) is the gate; delta testing only |

**Re-check after Phase 1 design**: no new violations. One item was
flagged for the Analyze gate and is now resolved (repair round 1,
2026-11-26): the error taxonomy lists are normative in spec FR-031
(408 retryable; 410/507 never-retry). The other flagged item stands:
(b) a new harness scenario (`redirect-loop`) is needed for the >20-hop
rule (research Decision 2).

## Project Structure

### Documentation (this feature)

```text
specs/003-phase-1-engine-vertical-slice/
├── spec.md              # Feature specification (input)
├── plan.md              # This file
├── research.md          # Phase 0 output (19 decisions, all sourced)
├── data-model.md        # Phase 1 output (Room v1: downloads/segments/heal_log + state machine)
├── quickstart.md        # Phase 1 output (validation guide: commands, harness runs, SC matrix)
├── contracts/
│   ├── download-engine.md  # DownloadEngine + injected LinkRefresher/ExecutionHost
│   ├── probe.md             # ProbeClient + ProbeResult
│   └── health.md            # ModuleDescriptor/HealthBus/DeviceProfile (observe-only)
├── tasks.md             # Phase 2 output (NOT created by /speckit-plan)
└── proof.md             # Written by Implement at 1.5 (the gate artifact)
```

### Source Code (repository root)

Phase 0 left placeholder shells in every module; Phase 1 replaces the
four named shells with real implementations. No new modules.

```text
core-network/src/main/java/com/dreamsofts/neodm/network/
├── ProbeClient.kt            # interface (contracts/probe.md)
├── OkHttpProbeClient.kt      # GET Range 0-0 first, manual redirect loop (≤20), trail
├── ContentDisposition.kt     # RFC 5987 parser (pure Kotlin)
├── FileNameSanitizer.kt      # sanitization + 255 UTF-8 byte cap (pure; no collision helper — Publisher owns collisions)
├── DownloadHttpClient.kt     # HTTP/1.1-only client factory (protocols=[HTTP_1_1], no OkHttp retry)
└── NetworkModule.kt        # Hilt: two OkHttpClient bindings (replaces placeholder object)

core-data/src/main/java/com/dreamsofts/neodm/data/
├── NeoDMDatabase.kt          # RoomDatabase v1, exportSchema=true
├── DownloadEntity.kt / SegmentEntity.kt / HealLogEntity.kt
├── DownloadDao.kt / SegmentDao.kt / HealLogDao.kt
├── DownloadRepository.kt     # repositories (Flow + suspend), single source of truth
└── DataModule.kt           # Hilt: database + DAOs + repositories (replaces placeholder object)

core-engine/src/main/java/com/dreamsofts/neodm/engine/
├── DownloadEngine.kt         # interface (contracts/download-engine.md)
├── EngineImpl.kt             # lifecycle: enqueue/pause/resume/cancel, worker, checkpoints
├── DownloadStateMachine.kt   # pure-Kotlin transition table (incl. dormant states)
├── ErrorClassifier.kt        # taxonomy (research Decision 7) + RetryPolicy (2s→60s ±25%, ≤5)
├── StallWatchdog.kt          # 20 s no-bytes → cancel call, re-queue from offset
├── SegmentWriter.kt          # FileChannel positional writes + force(false) ordering
├── SpacePreflight.kt         # StatFs + StorageManager.allocateBytes reservation
├── Publisher.kt              # single-pass SHA-256 verify + MediaStore IS_PENDING publish
├── Recovery.kt               # start-up reconcile: RUNNING→PAUSED, PENDING_ENTRY cleanup
├── LinkRefresher.kt          # interface only, no implementor (nullable injection)
├── ExecutionHost.kt          # interface; Phase 1 binding = dataSync FGS
└── di/EngineModule.kt        # Hilt wiring

core-runtime/src/main/java/com/dreamsofts/neodm/runtime/
├── ModuleDescriptor.kt / ModuleRegistry.kt
├── HealthBus.kt              # StateFlow<Map<String, HealthReport>>
├── DeviceProfile.kt          # LOW/MID/HIGH tier detection
├── HealLog.kt                # ring-buffer writer (redacted)
└── RuntimeModule.kt        # Hilt wiring (replaces placeholder object)
core-runtime/src/debug/java/.../FaultInjector.kt   # debug source set ONLY (SC-008 hooks)

app/src/main/java/com/dreamsofts/neodm/
├── NeoDMApplication.kt       # registers ModuleDescriptors at start
├── MainActivity.kt           # hosts debug NavHost (trigger + Health screens)
├── debug/DebugDownloadScreen.kt   # URL field + Start/Pause/Resume/Cancel + progress
├── debug/HealthScreen.kt          # HealthBus readout + tier
├── service/DownloadService.kt     # minimal dataSync FGS (started from the activity)
└── AndroidManifest.xml            # FOREGROUND_SERVICE_DATA_SYNC + service declaration

harness/src/main/kotlin/.../scenarios/
└── RedirectLoop.kt           # NEW scenario (research Decision 2) + SCENARIOS.md entry
                               # — one Scenario definition + one doc entry, per harness rules

tests (unit, per module — delta only, suites named by tasks):
├── core-network: probe order, redirect loop + credential stripping, RFC 5987,
│   sanitizer (traversal, 255-byte cap, reserved names, UTF-8 boundary)
├── core-engine: state-machine transitions (incl. all invalid pairs rejected,
│   dormant states never targeted), taxonomy per status code, retry math
│   (cap 300 s, backoff 2→60 s, jitter ±25%, 5 attempts), stall watchdog,
│   durability ordering (force-before-commit)
├── core-data: Room schema v1, DAO round-trips, checkpoint batching
├── core-runtime: tier mapping, HealthBus report/observe, HealLog ring bound
└── app: ArchUnit module boundaries, ApplicationId/ModuleSet (existing)
```

**Structure Decision**: the existing Phase 0 module map is kept
exactly — no new modules, no moved code. `:automation` gains a
separate `:mcp` module in Phase 7 per the owner's decision; that
extension is out of this phase and is not pre-built here.

## Design (phased build order — Implement follows this sequence)

> Numbering follows the spec (§1.1–§1.6), but the **build order** puts
> health (1.6) **before** the proof gate (1.5): the proof report must
> evidence SC-008 (health), so the health skeleton must exist before
> the report is written. Tasks order US5 (Phase 7) before US6 (Phase 8)
> the same way.

### 1.1 Probe (`:core-network`) — FR-001–FR-010, FR-029
`ProbeClient` + manual redirect loop + RFC 5987 parser + sanitizer.
Tests: harness `range-ok`, `no-range`, `head-405`, `weak-etag`,
`chunked`, `range-200`, `redirect-chain` + unit tests for
Content-Disposition/sanitization. **First deliverable**: probe
correctness is the foundation for everything downstream.

### 1.2 Data model + state machine (`:core-data`, `:core-engine`) — FR-011–FR-015
Room v1 (`downloads`/`segments`/`heal_log`, `data-model.md`) +
pure-Kotlin `DownloadStateMachine` + repository. **Compile
`:core-data` first** — the first KSP/Room build in this project
(research Decision 14); a KSP failure here is a Phase 1 blocker.
Tests: schema export, DAO round-trips, transition table (valid +
invalid pairs), dormant-state assertion.

### 1.3 Single-stream download → `.part` → publish (`:core-engine` + `:core-network`) — FR-016–FR-023
Worker (one HTTP/1.1 connection, `Accept-Encoding: identity`),
`SegmentWriter` (positional `FileChannel` writes),
`SpacePreflight` (StatFs + `allocateBytes`), single-pass
verify+publish (`Publisher`, research Decision 11), minimal dataSync
FGS (`DownloadService`, started from the debug activity). Tests:
harness `range-ok`/`slow`/`gzip-range`/`chunked`/`truncated-body` +
on-device 100 MB+ download (SC-001).

### 1.4 Pause / resume (`:core-engine`) — FR-024–FR-028, FR-030, FR-033–FR-038
`If-Range` resume with re-probe + validator compare, 200/416
handling, stall watchdog, retry policy + taxonomy, checkpointing
(tier cadence) + recovery. Tests: harness `dropped-connection`,
`reset-connection`, `mid-download-change`, `weak-etag`, `range-200`,
`out-of-range-416`, `rate-limited-429`, `unavailable-503`,
`signed-url-expiry` (410 → FAILED, no refresher), `disk-full` (507)
+ on-device kill test (SC-002, 0 bytes re-downloaded) and Wi-Fi→
mobile manual check (restated per spec clarification: a Wi-Fi drop
surfaces as ERROR → RETRY_WAIT → RUNNING from the durable offset —
the check asserts the download does **not** FAIL and resumes from its
offset; it does **not** assert a PAUSED state, which Phase 1 cannot
produce without network callbacks).

### 1.6 Health + runtime skeleton (`:core-runtime`) — FR-039–FR-042
`ModuleRegistry`, `HealthBus`, `DeviceProfile` (tier only),
`HealLog`, debug-only `FaultInjector`, engine descriptor
registration, debug Health screen. Tests: injected fault →
FAILED/DEGRADED, app alive (SC-008). Observe only — no Supervisor,
no Doctor repair, no Safe Mode.

### 1.5 Vertical-slice proof (GATE) — FR-023, SC-001–SC-009 (SC-007 is the report itself)
No new code. The Implement team writes
`specs/003-phase-1-engine-vertical-slice/proof.md`: test results,
on-device run details, hash matches, 1 GiB benchmark numbers
(harness `--file-size 1GiB`, research Decision 12). **Gate**: parent
review passes before any Phase 2 work starts. Gaps are recorded as
open, never claimed (quickstart.md "Known gaps").

## Risks & mitigations

| Risk | Mitigation |
|---|---|
| First KSP/Room build fails (never proven in this project) | Compile `:core-data` first (1.2 before 1.3); treat as blocker, not end-of-phase surprise |
| `redirect-loop` harness scenario missing | Add it in 1.1 (one Scenario + one doc entry); if it slips, proof records >20-hop as unit-test-only |
| No real phone available for SC-001/SC-002/benchmark | Proof report marks on-device rows **open**; gate does not pass on emulator claims |
| `Last-Modified` 1 s resolution misses a same-second change | Final SHA-256 verify is the backstop; recorded as a known limitation (research §Open items 5) |
| Android 15 dataSync 6 h cap during long proof runs | Proof downloads are minutes; service still implements `onTimeout` → checkpoint + clean stop |
| OkHttp transparent gzip vs ranged offsets | `Accept-Encoding: identity` on every ranged request (FR-022); harness `gzip-range` proves it |
| MediaStore name collision / orphan `IS_PENDING` | Collision rename + write-back; PENDING_ENTRY recovery rule (research Decision 11) |
| Taxonomy lists (408 / 410 / 507) | Confirmed in spec FR-031 by Analyze repair round 1 (2026-11-26): retryable = timeouts, resets, 408, 429, 5xx except 507; never-retry = 400/401/403/404/405/410/413/415/422/451/507. Tests (T045/T049/T050) assert exactly these lists; local ENOSPC stays a pause per FR-018, not a taxonomy class |

## Verification (summary — full matrix in `quickstart.md`)

- Local only, sandbox recipe (`refresh-truststore.sh` → `gradlew
  --stop` → `sandbox/run-build.sh`): `assembleDebug` for all five
  touched modules, named unit-test suites, ArchUnit boundary test,
  `lintDebug` (0 errors), `:harness:test` green before engine tests.
- Harness: every scenario in research Decision 19 asserted; request
  log (`/__harness/log`) proves no byte range fetched twice.
- On-device (real phone): SC-001, SC-002, Wi-Fi→mobile manual
  check (restated: ERROR → RETRY_WAIT → RUNNING from the durable
  offset, never FAIL — no PAUSED assertion), true disk-full preflight, 1 GiB publish benchmark.
- Proof report (1.5) + parent review = the Phase 1 gate.
- **Never** push to GitHub, **never** run CI in this phase
  (owner local-first rule: all phases 0–9 complete locally first).
- Hallmark gate at phase end (sloplint + Floor checklist) on the two
  debug screens; UI/UX Pro Max governs their polish.

## Complexity Tracking

> No constitution violations require justification. The taxonomy
> lists (408 retryable; 410/507 never-retry) are now normative in
> spec FR-031 (Analyze repair round 1, 2026-11-26); the new harness
> scenario (`redirect-loop`) is recorded in `research.md`. Neither
> adds a module, a dependency, or a new concept.
