# Implementation Plan: Phase 2.5–2.13 Combined — Full Engine

**Branch**: `008-phase-2-5-to-2-13-combined` | **Date**: 2026-11-27 | **Spec**: [spec.md](spec.md)

**Input**: Feature specification from `/specs/008-phase-2-5-to-2-13-combined/spec.md`

## Summary

This plan builds the rest of the Phase 2 engine in one combined pass — nine micro-phases, one spec, implement in per-user-story chunks with compile checks only, and a single verification gate + proof for 2.4–2.13 after the full phase (owner workflow decision 2026-11-27). The work is nine mechanisms on top of the Phase 1–2.4 engine, not a rewrite: (1) a **token-bucket speed limiter** — per-download + global buckets, `ForwardingSource` wrap at the two read sites, a throttle heartbeat that keeps the stall watchdog honest, and a full-speed-when-away bypass behind a default-OFF toggle; (2) **per-host learned limits** — the one `host_history` table, written only from 2.4's evidence rule, read by the next download's starting count and later by 6.1; (3) **checksum verification + publish** — the existing single-pass Publisher proven by a corrupted-byte scenario, MD5/SHA-1 compatibility, and the PUBLISHING-crash recovery definition; (4) the **execution ladder** — one UIDT job / dataSync FGS for user-visible work, WorkManager chunks or tap-to-resume for background, exact-alarm only with the user's grant, and the T048 auto-start policy settled (no auto-start except through a rung); (5) **FTP/FTPS** behind a new `Transport` interface (Commons Net 3.12.x, explicit TLS, passive only, `REST`+`RETR` per segment); (6) **proxy support** — OkHttp + `SocketFactory`, global + per-download, credentials as references, never silently direct; (7) **network policy** — `WAITING_NETWORK` wakes for loss, disallowance, and captive portals, with staggered backoff resume; (8) **self-heal core** — Supervisor + breaker, stall ladder, startup Doctor, journal-snapshot rebuild, crash-loop guard + Safe Mode, disk-full auto-resume, HealLog + diagnostics; (9) **low-end performance foundation** — tier knobs in `DeviceProfile`, pooled buffers, bounded dispatchers, tiered progress, pressure/thermal/battery reactions, Baseline/Startup Profiles, Macrobenchmark harness, and `perf-budgets.md` as targets. One Room migration (v2 → v3) carries all row changes for the nine micro-phases at once.

## Technical Context

**Language/Version**: Kotlin 1.9+ (JVM 17 toolchain, Temurin 17.0.21.1), Jetpack Compose / Room / Coroutines/Flow / OkHttp / Hilt

**Primary Dependencies**: `:core-engine` (engine, limiter wiring, transports, ladder, heal), `:core-network` (token bucket, `ThrottledSource`, proxy wiring, FTP client), `:core-data` (Room: `host_history`, `heal_log`, v2 → v3 migration, settings keys), `:core-runtime` (DeviceProfile knobs, Supervisor, Doctor, Presence, ModuleDescriptor), `:harness` (FTP/FTPS server scenario, proxy front, captive-portal + rate scenarios), `:app` (UIDT/FGS/WorkManager hosts, boot receiver, presence implementation, Self-heal activity screen), `:macrobenchmark` (new, 2.13). New shipped dependencies: Apache Commons Net 3.12.x (2.9, Apache-2.0, license-checked at implement time), `androidx.work:work-runtime-ktx` (2.8, Apache-2.0; not on the classpath today — verified by grep). Zero other new dependencies.

**Storage**: Room schema v2 → v3, one migration `Migration(2, 3)` with all new columns in one `ALTER TABLE` set: `downloads.speedLimitBytesPerSec` (LONG nullable), `downloads.proxyHost` (TEXT nullable), `downloads.proxyPort` (INTEGER nullable), `downloads.proxyCredentialRef` (TEXT nullable), `downloads.ftpCredentialRef` (TEXT nullable), `downloads.wifiOnly` (INTEGER NOT NULL DEFAULT 0), `downloads.allowMetered` (INTEGER nullable — NULL inherits the global rule; see research Decision 2.11-3). New tables: `host_history` (2.6), `heal_log` (2.12, ring buffer). Journal snapshot is a file, not a table (research Decision 2.12-2). `.part` files unchanged. Host not-before map, per-run host-limit cap, token buckets, presence, and the Supervisor breaker state are in-memory only.

**Testing**: Tests are written first per user story (tests MUST FAIL before implementation where they cover new behaviour) and compile-checked only (`compileDebugUnitTestKotlin` / `compileDebugKotlin`) during the build — **no unit/harness suite is executed per micro-phase** (owner workflow decision). The suites run once, in the combined Phase 2 verification pass: `:core-engine`, `:core-data`, `:core-network` debug unit tests + harness-backed engine tests (`SpeedLimiterHarnessTest`, `HostLimitsHarnessTest`, `VerifyHarnessTest`, `FtpHarnessTest`, `ProxyHarnessTest`, `NetworkPolicyHarnessTest`, chaos set) + `assembleDebug` + Macrobenchmark harness. `EngineTestKit` seams reused: recorded `delayMs` (timing asserted from records, never wall time), injectable stall threshold, test fakes for presence/connectivity/credentials. Delta testing only — the combined gate runs the suites named in `quickstart.md`, not unchanged suites.

**Target Platform**: Android only, minSdk 29, targetSdk 36. Engine code is pure Kotlin + Android Room; the UIDT/FGS/WorkManager/presence/screen code lives in `:app`.

**Project Type**: Android native app (multi-module Gradle: `:app`, `:core-runtime`, `:core-data`, `:core-network`, `:core-engine`, `:feature-*`, `:automation`, `:harness`, `:macrobenchmark` new).

**Performance Goals**: Hot path allocates nothing per chunk (pooled buffers); worker threads bounded per tier; progress conflated per tier tick; no per-read database or settings read; throttle wait never strands a worker past 100 ms; checkpoint bound from 2.3 unchanged; verify+publish stays one read pass.

**Constraints**: Android-only; library-first UI (one diagnostics screen in 2.12, nothing else); engine never knows UI (constitution V); Room is the single source of truth (VI); no silent background WebView refresh, ever; no auto-start except through a ladder rung (T048); no credential value in Room/logs/errors; never push to GitHub, never run CI (owner rule: all phases 0–9 complete locally first); the perf CI job is defined as a file only, never run.

**Scale/Scope**: 9 micro-phases, 35 user stories (2.5 ×6, 2.6 ×3, 2.7 ×3, 2.8 ×4, 2.9 ×3, 2.10 ×3, 2.11 ×4, 2.12 ×5, 2.13 ×4), 90 functional requirements (FR-501–FR-515, FR-601–FR-608, FR-701–FR-708, FR-801–FR-812, FR-901–FR-909, FR-1001–FR-1007, FR-1101–FR-1109, FR-1201–FR-1212, FR-1301–FR-1310), 35 success criteria (SC-5.1–SC-13.4). Files touched: ~45 engine/data/network/runtime/app files, 4 new harness scenarios, 1 new module (`:macrobenchmark`), tests per story. No module boundary moved except the new `Transport` interface and the new `:macrobenchmark` module.

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-checked after Phase 1 design.*

| Principle | Check | Result |
|---|---|---|
| I. Android-only, native Kotlin | Kotlin + Compose/Material 3, minSdk 29 / targetSdk 36; no iOS/desktop/web surface | PASS |
| II. Clean-room, 100% our own code | Apache Commons Net 3.12.x (Apache-2.0) + WorkManager (Apache-2.0) pass the license check at implement time; no Mister code/text copied; no YouTube downloader touched; harness FTP server is own test-only code | PASS |
| III. Research first, never guess | `research.md`: every external fact sourced (Okio 3.17.0 `ForwardingSource` verified by `javap`; Commons Net 3.12.0 reported latest; platform rules from review.md's developer.android.com sources); adopted defaults are named as adopted, with the reasoning and the owner-changeable note each | PASS |
| IV. Preview design is the law | One new screen (2.12 diagnostics) uses the design tokens; no reskin; all other surfaces are notifications/settings hooks | PASS |
| V. Modular architecture | `Transport` interface in `:core-engine`; buckets in `:core-network`, wiring in `:core-engine`; Supervisor/Doctor in `:core-runtime`; UIDT/FGS/WorkManager/presence in `:app` behind `ExecutionHost` / `PresenceProvider`; engine never knows UI; no boundary crossed | PASS |
| VI. Engine truth | Room single source of truth (v3 migration, `host_history`, `heal_log`); journal snapshot is a rebuild source only, never a second truth; statuses show only what the engine reports (`WAITING_NETWORK` with reasons, `VERIFYING`, Safe Mode banner); probe-before-download and validator-safe resume reused unchanged | PASS |
| VII. Low-end first | Tier knobs from day one of this spec (2.13 formalises them); throttle heartbeat + 1 KiB/s floor keep the watchdog honest on slow devices; bounded dispatchers replace the unbounded pool; pressure/thermal/battery reactions are specified, not bolted on | PASS |
| VIII. Self-heal from day one | Bounded healing everywhere: ladder budgets, breaker (≥3/10 min), Safe Mode, disk-full margin, journal rebuild that fails safe; HealLog makes every heal visible; honest limits stated (§13.8) | PASS |
| IX. Privacy and Play compliance | Credentials as `CredentialRef` only (Keystore+Tink store is 3.6); no secrets in logs; `SCHEDULE_EXACT_ALARM` only, never `USE_EXACT_ALARM`; no direct battery-optimization request; no ads in the download path; diagnostics export redacted, no cloud upload by default | PASS |
| X. Verify before delivery | `quickstart.md` names the combined-gate suites per SC; no per-micro-phase gate (owner workflow decision) — the gate runs once, after the full phase, with test names attributing failures to their micro-phase; on-device rows (UIDT/FGS, reboot, Wi-Fi switching, captive portal, 2.0 spike, 2.13 calibration) stay explicitly open | PASS |

**Re-check after Phase 1 design**: no gate failed. Two boundary judgments are recorded as explicit spec decisions, not unresolved: (1) the 2.5 throttle heartbeat feeds the watchdog (research Decision 2.5-3) — it does not weaken stall detection, it keeps it meaningful under throttling; (2) the 2.12 mirror step is a hook with no implementor (research Decision 2.12-1) — it is skipped with a HealLog entry, never faked as a recovery. The single v2 → v3 migration carrying all nine micro-phases' row changes is a deliberate consequence of the combined spec (one migration, not six); the schema JSON is regenerated once and committed.

## Project Structure

### Documentation (this feature)

```text
specs/008-phase-2-5-to-2-13-combined/
├── plan.md              # This file
├── research.md          # Phase 0 output
├── data-model.md        # Phase 1 output
├── quickstart.md        # Phase 1 output
├── contracts/           # Phase 1 output
│   └── phase-2-5-to-2-13.md
├── checklists/
│   ├── requirements.md
│   └── phase-2-5-to-2-13.md
└── tasks.md             # Phase 2 output
```

### Source Code (repository root)

```text
core-network/src/main/java/com/dreamsofts/neodm/network/
├── TokenBucket.kt            # NEW (2.5): pure token bucket, FIFO wait queue
├── ThrottledSource.kt        # NEW (2.5): ForwardingSource, post-acquire wait, heartbeat
├── SpeedLimiter.kt           # NEW (2.5): global + per-download bucket registry
├── FtpTransport.kt           # NEW (2.9): Commons Net FTPClient wrapper behind Transport
├── FtpsTransport.kt          # NEW (2.9): FTPSClient wrapper (explicit TLS, PROT P)
└── NetworkModule.kt          # CHANGED (2.10): proxy wiring (OkHttp proxy/authenticator, SOCKS factory)

core-engine/src/main/java/com/dreamsofts/neodm/engine/
├── Transport.kt              # NEW (2.9): Transport interface (HTTP + FTP behind it)
├── HttpTransport.kt          # NEW (2.9): existing HTTP path moved behind the interface
├── EngineImpl.kt             # CHANGED (2.5 wrap sites + watchdog liveness; 2.6 launch gate;
│                             #   2.7 verify wiring assertions; 2.11 WAITING_NETWORK entry;
│                             #   2.12 stall ladder hookup + disk-full resume; 2.13 dispatcher)
├── StallWatchdog.kt          # CHANGED (2.5): liveness supplier is max(lastByteAtMs, throttleWaitAtMs)
├── SegmentHandle.kt          # CHANGED (2.5): throttleWaitAtMs volatile (in EngineImpl handles)
├── HostHistory.kt            # NEW (2.6): learned-limit read/write + EWMA throughput
├── Publisher.kt              # CHANGED (2.7): MD5/SHA-1 expected-hash path (verify only)
├── NetworkPolicy.kt          # NEW (2.11): ConnectivityManager observer + rule evaluation
├── ExecutionHost.kt          # UNCHANGED interface; implementations in :app (2.8)
├── Supervisor.kt             # NEW (2.12, :core-runtime): module restart + breaker — see below
└── di/EngineModule.kt        # CHANGED: new wirings (limiter, transports, policy, host history)

core-runtime/src/main/java/com/dreamsofts/neodm/runtime/
├── DeviceProfile.kt          # CHANGED (2.13): tier knob table (connections, buffer, tick, checkpoint)
├── BufferPool.kt             # NEW (2.13): pooled byte buffers, tier-sized, trimmable
├── PresenceProvider.kt       # NEW (2.5): Presence interface (screen + foreground)
├── Supervisor.kt             # NEW (2.12): restart + backoff + circuit breaker
├── Doctor.kt                 # NEW (2.12): startup checks + reconcile + orphan resolution
├── JournalSnapshot.kt        # NEW (2.12): atomic file snapshot read/write
├── SafeMode.kt               # NEW (2.12): marker file + sliding window + mode state
└── HealLog.kt                # CHANGED (2.12): Room-backed ring buffer (was in-memory)

core-data/src/main/java/com/dreamsofts/neodm/data/
├── DownloadEntity.kt         # CHANGED: speedLimitBytesPerSec, proxyHost/Port/CredentialRef,
│                             #   ftpCredentialRef, wifiOnly, allowMetered (schema v3)
├── HostHistoryEntity.kt      # NEW (2.6): host_history table
├── HealLogEntity.kt          # NEW (2.12): heal_log table
├── CredentialRef.kt          # NEW (2.9/2.10): opaque credential reference value type
├── EngineSettings.kt         # CHANGED: global cap, fullSpeedWhenAway, proxy, Wi-Fi-only,
│                             #   metered rule keys (2.5/2.10/2.11)
├── NeoDMDatabase.kt          # version 2 → 3
├── DataModule.kt             # register Migration(2, 3); provide credential-store interface
└── Migrations.kt             # NEW: MIGRATION_2_3 (one ALTER TABLE set + two new tables)
core-data/schemas/             # regenerated schema JSON for v3 (committed; also regenerate missing v2 JSON)

harness/src/main/kotlin/com/dreamsofts/neodm/harness/
├── scenarios/
│   ├── FtpScenarios.kt       # NEW (2.9): minimal FTP/FTPS server (own test-only code)
│   ├── ProxyScenarios.kt     # NEW (2.10): local proxy fronting the file server
│   ├── NetworkScenarios.kt   # NEW (2.11): captive-portal scenario
│   └── RateScenarios.kt      # NEW (2.5): fast file serving for rate measurement (or reuse existing)
└── ...                       # existing scenarios reused (connection-limit, corrupted-byte, slow-range)

app/src/main/java/com/dreamsofts/neodm/
├── execution/
│   ├── UidtHost.kt           # NEW (2.8): UIDT job (API 34+, one job, engine-wide)
│   ├── FgsHost.kt            # NEW (2.8): dataSync FGS (API 29–33) + onTimeout checkpoint
│   ├── WorkChunkHost.kt      # NEW (2.8): WorkManager chunks + re-schedule + tap-to-resume
│   ├── ExactAlarmHost.kt     # NEW (2.8): SCHEDULE_EXACT_ALARM rung + settings guide
│   └── BootReceiver.kt       # NEW (2.8): re-schedule + resume notification, never auto-start
├── presence/
│   └── AppPresenceProvider.kt # NEW (2.5): screen + lifecycle → PresenceProvider
├── service/DownloadService.kt # CHANGED (2.8): FGS timeout handling
└── ui/debug/
    └── SelfHealActivityScreen.kt # NEW (2.12): HealLog list + diagnostics export

macrobenchmark/               # NEW module (2.13): startup + download benchmarks
└── src/main/java/com/dreamsofts/neodm/benchmark/...

core-engine/src/test/java/com/dreamsofts/neodm/engine/
├── TokenBucketTest.kt, ThrottledSourceTest.kt, SpeedLimiterTest.kt   # NEW (2.5)
├── SpeedLimiterHarnessTest.kt  # NEW (2.5): SC-5.1–SC-5.6 (run in combined gate)
├── HostLimitsHarnessTest.kt    # NEW (2.6): SC-6.1–SC-6.3
├── VerifyHarnessTest.kt        # NEW (2.7): SC-7.1–SC-7.3
├── FtpHarnessTest.kt           # NEW (2.9): SC-9.1–SC-9.3
├── ProxyHarnessTest.kt         # NEW (2.10): SC-10.1–SC-10.3
├── NetworkPolicyHarnessTest.kt # NEW (2.11): SC-11.1–SC-11.4
├── ChaosTest.kt                # NEW (2.12): SC-12.1–SC-12.5 (first chaos set)
└── EngineTestKit.kt            # CHANGED: presence/connectivity/credential fakes
core-data/src/test/java/com/dreamsofts/neodm/data/
└── MigrationTest.kt            # CHANGED: migration 2→3 preserves rows + new tables (2.5–2.13)
```

**Structure Decision**: No existing module boundary is moved. Two additions only: the `Transport` interface (the plan's 2.9 requirement — HTTP moves behind it so FTP plugs in without the planner branching) and the `:macrobenchmark` module (the standard home for Macrobenchmark; it depends on `:app` for the benchmarked build and on nothing else).

## Implementation Phases (for the Tasks stage — dependency order)

### Phase A — Pure pieces first (no engine wiring): 2.5 + 2.6 foundations

1. `TokenBucket` + `ThrottledSource` + `SpeedLimiter` (`:core-network`), with unit tests (bucket math, FIFO fairness, heartbeat, slice/cancel behaviour).
2. `HostHistory` read/write + EWMA (`:core-engine` + `:core-data` entity), with unit tests.
3. `CredentialRef` value type + credential-store interface (`:core-data`), with the in-memory test provider.
4. `PresenceProvider` interface (`:core-runtime`) + `:app` implementation + test fake.

### Phase B — Persisted state (one migration)

5. `DownloadEntity` new columns, `host_history` + `heal_log` tables, `NeoDMDatabase` v3, `MIGRATION_2_3`, registration, regenerated schema JSON (v3 — and the missing v2 JSON), migration test. `EngineSettings` new keys (global cap, full-speed-when-away, proxy, Wi-Fi-only, metered).

### Phase C — Engine wiring, per micro-phase in order

6. **2.5**: wrap the two read sites; watchdog liveness = max(...); settings observation → live rate changes; per-download bucket lifecycle (prune on terminal); `throttleWaitAtMs` on handles.
7. **2.6**: supervisor launch gate reads the learned limit; evidence consumer writes the table (−1); completion writes (+1, EWMA unthrottled only); starting count from history.
8. **2.7**: enqueue-time expected-hash validation (32/40/64 hex by algorithm); verify wiring assertions (VERIFYING entered, `actualHash` persisted, mismatch → `HASH_MISMATCH` + pending entry deleted); PUBLISHING-crash row states defined for the Doctor.
9. **2.9**: `Transport` interface; HTTP moved behind it; `FtpTransport`/`FtpsTransport` (Commons Net, passive, `REST`+`RETR`, fallback); harness FTP server.
10. **2.10**: proxy wiring in `NetworkModule` (OkHttp proxy/authenticator, SOCKS factory) + FTP `setSocketFactory`; global + per-download config; 407 → `PROXY_AUTH_FAILED`; never-direct rule.
11. **2.11**: `NetworkPolicy` observer + rule evaluation; `WAITING_NETWORK` entry/exit; Wi-Fi-only/metered/captive-portal rules; staggered backoff resume; recovery leaves rows waiting.
12. **2.8**: `ExecutionHost` implementations (`UidtHost`, `FgsHost`, `WorkChunkHost`, `ExactAlarmHost`, `BootReceiver`); chunk boundaries with checkpoints; tap-to-resume notification; T048 auto-start rule enforced (recovery/boot never start); 2.0 spike results table (template + documented-rule branches).
13. **2.12**: `Supervisor` + breaker; stall ladder (recycle → reduce → refresh → mirror-hook → FAILED); `Doctor` (quick-check, invariants, reconcile, orphan scan); journal snapshot read/write + rebuild; crash-loop guard + Safe Mode; disk-full auto-resume; `heal_log` Room table; Self-heal activity screen + redacted diagnostics export; `FaultHooks` extension.
14. **2.13**: `DeviceProfile` tier knob table; `BufferPool` (engine + Publisher read from it); bounded worker dispatcher (replaces the cached pool); tiered progress tick; pressure/thermal/battery reactions; Baseline + Startup Profiles; `:macrobenchmark` module; `perf-budgets.md`; perf CI job file (defined, never run).

### Phase D — Compile gates (per micro-phase, compile only)

15. After each micro-phase's chunks: `compileDebugKotlin` + `compileDebugUnitTestKotlin` + `assembleDebug` via the sandbox recipe must pass before the next micro-phase starts. No suite is executed; no proof is written. A compile failure stops the line — the next micro-phase does not start on a red build.

### Phase E — Combined verification (later pass, not this spec's tasks)

16. One gate + one proof for 2.4–2.13: the suites in `quickstart.md` §2, the SC greps in §3, `assembleDebug`, and the proof report. Test names attribute failures to their micro-phase. On-device rows are listed open, never claimed.

## Risks

| Risk | Impact | Mitigation |
|---|---|---|
| Throttle wait strands a worker past pause/cancel | User pause feels dead; watchdog false stall | 100 ms slices + cancel check each slice; heartbeat feeds the watchdog (research Decisions 2.5-2/2.5-3) |
| Global bucket starves a download | One download never progresses under the global cap | FIFO wait queue + chunk-sized acquires (research Decision 2.5-4); SC-5.2 proves both downloads progress |
| Learned limit oscillates (evidence then success) | Host flaps between limits | ±1 steps with tier bounds; evidence only from the 2.4 rule, never from heals or stalls |
| FTPS certificate handling | Untrusted cert silently accepted, or valid cert rejected | Explicit TLS with the platform trust store; untrusted → clear TLS error, never silent accept; harness FTPS proves the path |
| Proxy fallback to direct | User's privacy/network reason defeated silently | Never-direct rule (FR-1005) + proxy-log proof in SC-10.1; loopback is the only bypass |
| UIDT/FGS behaviour differs per OEM/Android version | Ladder rung fails on some devices | 2.0 spike measurements stay open; ladder takes the conservative branch where unmeasured; on-device rows list the versions |
| Doctor rebuild deletes user data | Data loss on a corrupt DB | Rebuild fails safe (`DB_CORRUPT`, nothing deleted); journal snapshot is a rebuild source, never a second truth |
| Safe Mode entered spuriously | User loses optional modules for no reason | Marker file + 10-minute window + ≥3 crashes; clean 10 minutes or user action exits; banner explains |
| Macrobenchmark without a device | 2.13 numbers claimed without measurement | Harness exists and runs; numbers stay open rows in `perf-budgets.md`; targets never presented as measurements |
| Single v2 → v3 migration breaks an old install | Crash loop on first launch | Explicit `Migration` (one ALTER set + two tables), migration test, regenerated schema JSON; never destructive fallback |
| Combined build hides a micro-phase regression until the gate | Late discovery | Per-micro-phase compile gates (Phase D) + tests written first per story (fail-first, compile-checked); the gate attributes failures by test name |

## Complexity Tracking

> Fill ONLY if Constitution Check has violations that must be justified

| Violation | Why Needed | Simpler Alternative Rejected Because |
|---|---|---|
| One v2 → v3 migration for nine micro-phases (instead of one migration per phase) | The combined spec builds 2.5–2.13 together; nine migrations for one build would be churn with no benefit — the migration is still explicit, tested, and committed | Per-phase migrations would force nine schema versions for one release train step; the single migration is the direct consequence of the owner's combined-build decision |
| New `:macrobenchmark` module | Macrobenchmark must live in its own module by Android tooling rules; it cannot live in `:app` | Putting benchmarks in `:app` is not supported by the Macrobenchmark Gradle plugin |
| New `Transport` interface (HTTP moves behind it) | 2.9 requires FTP behind the same planner/workers; without the interface the engine would branch on transport in every worker path | Branching on transport in the workers would duplicate the retry/checkpoint/recovery logic per transport |
| No other complexity added | — | — |
