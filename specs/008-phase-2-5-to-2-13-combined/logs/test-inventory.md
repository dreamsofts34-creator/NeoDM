# Test inventory — Phase 2.5–2.13 combined build (spec 008, T111)

Date: 2026-11-27. Every test file written across chunks 1–10, with its
micro-phase, the SCs it covers, and the harness environment it needs.
**Counts are `@Test` annotation counts, not executed results** — no suite
in this spec has been executed yet (owner workflow: testing once, in the
combined Phase 2 verification gate). Files are listed by the module that
runs them; the gate command list is `quickstart.md` §2.

## Environment key

- **unit** — pure JVM unit test, no harness. Runs in the module's
  `testDebugUnitTest` suite.
- **fake** — runs against the fake harness by default (in-process,
  `FakeHarness`); no live server needed.
- **real** — runs against the live fault-injection harness only
  (`assumeTrue(server is RealHarness)` or an env gate); needs a freshly
  restarted 64 MiB harness (`NEODM_HARNESS_BASE_URL` set,
  `NEODM_HARNESS_FILE_SIZE=67108864`).
- **fake+real** — harness-agnostic: fake by default, real when
  `NEODM_HARNESS_BASE_URL` is set; legs that need the real server gate
  themselves with `assumeTrue`.

## Chunk 1 — Setup + Foundational (T001–T015)

No test file was written in chunk 1 (its three test tasks T004/T006/T014
were carried into chunk 2 — see below). Production code only.

## Chunk 2 — 2.5 Speed limiter (T016–T030 + T004/T006/T014)

| File | Tests | SCs | Env |
|---|---|---|---|
| `core-network/.../network/TokenBucketTest.kt` (T004) | 7 | SC-5.1 (bucket rules) | unit |
| `core-network/.../network/ThrottledSourceTest.kt` (T006) | 3 | SC-5.1/5.5 (post-acquire charging, slice/cancel, heartbeat) | unit |
| `core-data/.../data/MigrationTest.kt` (T014 + T036 schema legs, chunk 3) | 5 | SC-6.3 (exactly one `host_history` table, exact columns vs `3.json`, migration + fresh-create legs) | unit (Room, schema JSONs) |
| `core-engine/.../engine/SpeedLimiterHarnessTest.kt` (T016–T028) | 12 | SC-5.1–SC-5.6 | fake+real — real legs need the 64 MiB file. T017 (`slow-range`) is **real-only** (the scenario 404s on the fake). T026 completion leg runs on the fake with a 40 KiB file (64 MiB at 1 KiB/s would take ~18 h); the real leg proves the no-stall property over a 10 s window. T028 throttled-exclusion leg is a `HostHistory`-level assertion, executed with US-6.3. Rates are measured between two row-milestone crossings (the durable offset lags live progress by up to one 4 MiB checkpoint interval). |

## Chunk 3 — 2.6 Per-host learned limits (T031–T038)

| File | Tests | SCs | Env |
|---|---|---|---|
| `core-engine/.../engine/HostLimitsHarnessTest.kt` (T031, T034, T036 heal leg) | 3 | SC-6.1, SC-6.2, SC-6.3 (heal leg) | fake+real — fake uses the `connectionLimit` constructor param (default 2); the real leg adapts to the harness's `--connection-limit` via env `NEODM_HARNESS_CONNECTION_LIMIT` / sysprop `neodm.harness.connectionLimit` (default 2). The chaos-set leg (injected stall → supervisor reduce) is added with the 2.12 chaos set. |

## Chunk 4 — 2.7 Checksum verification + publish (T039–T045)

| File | Tests | SCs | Env |
|---|---|---|---|
| `core-engine/.../engine/VerifyHarnessTest.kt` (T039, T041) | 5 | SC-7.1, SC-7.2 | fake+real — works at any harness file size (corruption flips the byte at `size/2`). The no-auto-retry leg slices the request log by size (the real harness log accumulates across tests). The SIZE_MISMATCH leg is pinned through the kit's `FakePublisher` — no harness path can deliver a short `.part` to `publishStep` (the transfer layer fails a truncated body first). MD5/SHA-1 legs live here (T041's `HashAlgorithmTest.kt` alternative was **not** created — see "Not written" below). |
| `core-engine/.../engine/RecoveryTest.kt` — T043 legs appended (file pre-exists from 2.3) | 15 total in file | SC-7.3 (PUBLISHING orphan republish-if-intact / delete-if-damaged, exactly once; completed rows carry `actualHash`) | unit — in-memory repository, no harness needed. Note: the second `reconcile()` still *reports* the row as republish-ready until the engine republishes it; that re-report is not a second resolution. |

## Chunk 5 — 2.9 FTP/FTPS (T046–T054)

| File | Tests | SCs | Env |
|---|---|---|---|
| `core-engine/.../engine/FtpHarnessTest.kt` (T046, T050, T052) | 7 | SC-9.1, SC-9.2, SC-9.3 | **real-only** — needs the harness FTP/FTPS server + 64 MiB file. |

## Chunk 6 — 2.10 Proxy support (T055–T061)

| File | Tests | SCs | Env |
|---|---|---|---|
| `core-engine/.../engine/ProxyHarnessTest.kt` (T055, T057, T059) | 9 | SC-10.1, SC-10.2, SC-10.3 | **real-only** — needs the harness proxy front + 64 MiB file. The harness binds four extra ports by default (18031–18034); the gate environment must leave them free. Wrong-credentials leg: exactly 2 proxy attempts, both 407 (depends on the authenticator refusing a second 407 challenge). |
| `core-network/.../network/ProxySupportTest.kt` (supporting unit tests for the T056/T058/T060 wiring — not named in tasks.md) | 21 | SC-10.1–SC-10.3 (selector, loopback bypass, SOCKS factory, authenticator, `PROXY_UNREACHABLE` mapping) | unit — loopback sockets only, no harness. |

## Chunk 7 — 2.11 Network policy (T062–T070)

| File | Tests | SCs | Env |
|---|---|---|---|
| `core-engine/.../engine/NetworkPolicyHarnessTest.kt` (T062, T064, T066, T068) | 11 | SC-11.1–SC-11.4 | fake+real — fake uses a 100 ms checkpoint cadence (`DeviceProfile(MID, 100)`) and the `slow` scenario; real legs use `range-ok` with 10 ms polling on the 64 MiB file. Captive-portal counters are per harness start (closure state); the real harness needs a fresh start per suite run (no reset endpoint). Resume delays are asserted from the kit's recorded `delays` (2.4 backoff number, 2 s ±25% jitter — the jitter is the anti-herd stagger). The Wi-Fi→mobile "no further bytes" proof is the frozen durable offset, not the request log. |
| `core-engine/.../engine/NetworkPolicyTest.kt` (supporting unit tests for the T063/T065/T069 rule matrix — not named in tasks.md) | 17 | SC-11.1–SC-11.4 (precedence, per-download override, meteredness-from-snapshot) | unit — pure rule matrix, no harness. |

## Chunk 8 — 2.8 Execution ladder (T071–T081)

No harness suite — SC-8.1–SC-8.4 are covered by the `:app` execution
unit tests below plus the `RecoveryTest` T078 legs (chunk 8, reboot).
All files are new, in `app/src/test/java/com/dreamsofts/neodm/execution/`.

| File | Tests | SCs | Env |
|---|---|---|---|
| `UidtHostTest.kt` (T071) | 6 | SC-8.1 (one UIDT job, estimate after probe, Stop checkpoints) | unit — fakes, no harness |
| `WorkChunkHostTest.kt` (T074) | 6 | SC-8.2 (chunk boundary + checkpoint, resume, refused chunk → tap-to-resume, `Data` carries only IDs) | unit |
| `ExactAlarmHostTest.kt` (T076) | 4 | SC-8.3 (grant → FGS start, no grant → fallback) | unit |
| `ForbiddenPermissionsTest.kt` (T076) | 1 | SC-8.3 (grep-backed: `USE_EXACT_ALARM` / `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` nowhere in the build) | unit (reads the source tree) |
| `HostSelectorTest.kt` (T071–T076 support) | 4 | SC-8.1–SC-8.3 (rung selection by API level / grant) | unit |
| `ChunkRunnerTest.kt` (T074 support) | 5 | SC-8.2 (chunk execution + checkpoint) | unit |
| `BootHandlerTest.kt` (T078 support) | 2 | SC-8.4 (boot re-schedules, never auto-starts) | unit |
| `RecoveryTest.kt` — T078 legs appended (file pre-exists from 2.3) | (15 total, see chunk 4) | SC-8.4 (rows + offsets survive a simulated reboot, nothing auto-starts, crashed RUNNING rests at PAUSED) | unit |

## Chunk 9 — 2.12 Self-heal core (T082–T097)

| File | Tests | SCs | Env |
|---|---|---|---|
| `core-engine/.../engine/ChaosTest.kt` (T082, T085, T090 + T036 chaos leg) | 18 | SC-12.1, SC-12.2, SC-12.4, SC-6.3 (chaos leg) | fake+real — fake by default, real when `NEODM_HARNESS_BASE_URL` is set; every size is read from the row / `srv().fileSize()`, never assumed. Disk-full legs throttle to 2 MiB/s so the mid-file pause lands deterministically. |
| `core-runtime/.../runtime/DoctorTest.kt` (T086/T087 support — not named in tasks.md) | 10 | SC-12.2 (rebuild from journal + `.part` scan + re-probe, fail-safe `DB_CORRUPT`) | unit — no harness |
| `core-runtime/.../runtime/JournalSnapshotTest.kt` (T087 support — not named in tasks.md) | 9 | SC-12.2 (atomic journal snapshot write/read) | unit — no harness |
| `core-runtime/.../runtime/SupervisorTest.kt` (T096 support — not named in tasks.md) | 14 | SC-12.1 (breaker ≥3/10 min, cooldown, HALF-OPEN one try) | unit — no harness |
| `core-runtime/.../runtime/SafeModeTest.kt` (T088) | 10 | SC-12.3 (≥3 crashes/10 min → Safe Mode; 10 clean minutes or user action exits) | unit — marker file on disk, no harness |
| `core-runtime/.../runtime/HealLogTest.kt` (T092) | 9 | SC-12.5 (every heal logged; diagnostics export contains no secret — grep-backed; honest-limits note on the screen) | unit — no harness |

## Chunk 10 — 2.13 Low-end performance foundation (T098–T109)

| File | Tests | SCs | Env |
|---|---|---|---|
| `core-runtime/.../runtime/DeviceProfileTest.kt` (T098) | 11 | SC-13.1 (tier mapping + every knob follows the tier; grep-backed no-hardcoded-knob assertion) | unit — no harness |
| `core-engine/.../engine/HotPathTest.kt` (T100) | 4 | SC-13.2 (zero allocation per chunk on the hot path; worker threads within the tier bound; hash matches) | fake+real — real legs need the 64 MiB file (`NEODM_HARNESS_FILE_SIZE=67108864`); the 4-parallel real leg runs 4 × 64 MiB. |
| `core-runtime/.../runtime/PressureReactionTest.kt` (T103) | 9 | SC-13.3 (fake signals: memory pressure shrinks pools; thermal ≥ moderate reduces connections/stops new starts; battery saver drops concurrency; no bytes lost) | unit — fake signals, no harness |
| `core-engine/.../engine/PublishStreamTest.kt` (T101 support — not named in tasks.md) | 3 | SC-13.2 (`PublishStream.copyWithHash` allocation proof) | unit — pure JVM, no harness needed |

**Coverage note (from the T109 gate record):** `:core-runtime` test
sources are covered for the first time by the chunk-10 compile gate —
chunk 9's gate never compiled them, which hid two latent 2.12 test
defects (JournalSnapshot param order, SupervisorTest missing arg) that
chunk 10 fixed. The combined gate must run `:core-runtime:testDebugUnitTest`
(see the fixed `quickstart.md` §2).

## Not written (named as an alternative, satisfied elsewhere)

- `HashAlgorithmTest.kt` — T041 allowed the MD5/SHA-1 tests in
  `VerifyHarnessTest.kt` *or* a `HashAlgorithmTest.kt`. They live in
  `VerifyHarnessTest.kt`; no separate file was created. Not a gap.

## Pre-existing files — NOT part of this inventory (earlier phases)

These run in the same suites but were written before spec 008; the
combined gate runs them as regression coverage, not as 2.5–2.13 proof:
`EngineFaultTest` (Phase 1/2.1/2.2), `ConnectionPolicyTest` (2.1),
`EngineTest`, `SegmentPlannerTest`, `ErrorClassifierTest`,
`HostWaitRegistryTest`, `RetryHarnessTest`, `EngineHarnessTest`,
`ResumeHarnessTest`, `ResumeTest`, `ErrorHarnessTest` (2.4 and earlier),
`ProbeTest`, `ProbeHarnessTest`, `RetryAfterTest`, `NetworkModuleTest`
(core-network), `DataModuleTest`, `DataTest`, `DatabaseHealthGateTest`
(core-data), `HealthTest`, `RuntimeTest`, `RuntimeModuleTest`
(core-runtime, Phase 0/1), `ModuleSetTest`, `ApplicationIdTest`,
`ArchitectureTest`, `HealthScreenTest` (:app, Phase 0/1),
`harness/src/test/...` (Phase 0/2.2 — incl. `SlowRangeScenarioTest`,
`ScenariosDocTest`), and the `feature-*` placeholder tests. Test helpers
modified by 008 chunks (not test files): `EngineTestKit`
(`presenceProvider`, `hostHistoryDao` params), `FakeHarness`
(`connectionLimit` param, `corrupted-byte` flip), `EngineTestFakes`.

## Totals (008 scope, @Test counts — unexecuted)

- Unit files: TokenBucketTest 7, ThrottledSourceTest 3, MigrationTest 5,
  ProxySupportTest 21, NetworkPolicyTest 17, 7 × :app execution tests 28,
  DoctorTest 10, JournalSnapshotTest 9, SupervisorTest 14, SafeModeTest 10,
  HealLogTest 9, DeviceProfileTest 11, PressureReactionTest 9,
  PublishStreamTest 3 — **156 unit tests**.
- Harness files: SpeedLimiterHarnessTest 12, HostLimitsHarnessTest 3,
  VerifyHarnessTest 5, FtpHarnessTest 7, ProxyHarnessTest 9,
  NetworkPolicyHarnessTest 11, ChaosTest 18, HotPathTest 4 — **69 harness
  tests** (plus RecoveryTest's 15, of which the T043 + T078 legs are 008
  additions — the file's pre-008 legs are 2.3/2.4 regression coverage).
