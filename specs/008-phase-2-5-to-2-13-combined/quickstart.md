# Quickstart: Phase 2.5–2.13 Combined — Full Engine

**Feature**: `008-phase-2-5-to-2-13-combined` | **Spec**: `spec.md` | **Plan**: `plan.md`

## Workflow rule (owner decision 2026-11-27 — read first)

2.5–2.13 are built together in per-user-story chunks with **compile checks only**. No unit/harness suite is executed per micro-phase, no per-micro-phase gate is run, and no per-micro-phase `proof.md` is written. Tests are written first per story and compile-checked; they are **executed once, in the combined Phase 2 verification pass** (one gate + one proof for 2.4–2.13). Test names attribute failures to their micro-phase.

## Prerequisites

- Toolchain: JDK 17 Temurin (`~/.local/jdk17`), Android SDK (`~/Android/sdk`, compileSdk 36), Gradle 8.14.3, env file `~/workspace/project-neo/ANDROID_ENV.sh`.
- Every JVM needs `-Djava.net.preferIPv4Stack=true` (carried by `JAVA_TOOL_OPTIONS`).
- Refresh the truststore before every build: `~/workspace/project-neo/sandbox/refresh-truststore.sh`.
- Stop the host Gradle daemon first if the daemon lock blocks: `./gradlew --stop`.
- Run builds/tests with `~/workspace/project-neo/sandbox/run-build.sh [task...]` (read the quoting trap in `~/AGENTS.md` first: no single/double quotes, backticks, or bare `$` inside the chroot block).
- **NEVER push to GitHub and NEVER run CI** — owner rule: all phases (0–9) complete locally first. The perf CI job (2.13) is defined as a file only.

## 1. Compile checks (per micro-phase — the only gate during the build)

After each micro-phase's chunks, all three must pass before the next micro-phase starts:

```bash
~/workspace/project-neo/sandbox/run-build.sh :core-engine:compileDebugKotlin :core-data:compileDebugKotlin :core-network:compileDebugKotlin :core-runtime:compileDebugKotlin :app:compileDebugKotlin
~/workspace/project-neo/sandbox/run-build.sh :core-engine:compileDebugUnitTestKotlin :core-data:compileDebugUnitTestKotlin :core-network:compileDebugUnitTestKotlin :core-runtime:compileDebugUnitTestKotlin :app:compileDebugUnitTestKotlin
~/workspace/project-neo/sandbox/run-build.sh assembleDebug
```

A compile failure stops the line — the next micro-phase does not start on a red build. Test *code* is compiled by the second command; test *execution* waits for the combined gate (§2).

## 2. Combined verification pass (later — NOT run during the build)

One gate + one proof for 2.4–2.13, after the full phase. Live gates need a freshly restarted 64 MiB harness + `NEODM_HARNESS_BASE_URL` + `NEODM_HARNESS_FILE_SIZE=67108864`. Harness start (from `~/workspace/project-neo`, `JAVA_HOME=$HOME/.local/jdk17`, `JAVA_TOOL_OPTIONS=-Djava.net.preferIPv4Stack=true`): `~/toolchain-scratch/harness-install/bin/harness --host 0.0.0.0 --file-size 64MiB` — listeners HTTP 18080, HTTPS 18443, h2-only 18444, tls-both 18445 (ports in `harness/.../HarnessConfig.kt`). Kill with `pkill -f "com.dreamsofts.neodm.harness.Main[K]t"`. The harness also binds proxy ports 18031–18034 by default — the gate environment must leave them free (part of `HarnessConfig.validate()`'s distinct-ports check). Do NOT trust `sandbox/STATUS.md` for harness commands: it is a Phase 0-era doc and contains none.

```bash
# Unit suites (delta only — the suites named here, not unchanged suites)
~/workspace/project-neo/sandbox/run-build.sh :core-engine:testDebugUnitTest :core-data:testDebugUnitTest :core-network:testDebugUnitTest :core-runtime:testDebugUnitTest :app:testDebugUnitTest :harness:test
# Harness suites, one per micro-phase (test names attribute failures)
#   2.4 RetryHarnessTest · 2.5 SpeedLimiterHarnessTest · 2.6 HostLimitsHarnessTest
#   2.7 VerifyHarnessTest · 2.8 no harness suite — SC-8.1–SC-8.4 are the :app
#       execution unit tests (app/src/test/.../execution/) + RecoveryTest T078 legs
#   2.9 FtpHarnessTest · 2.10 ProxyHarnessTest
#   2.11 NetworkPolicyHarnessTest · 2.12 ChaosTest
#   2.13 HotPathTest (core-engine harness; real legs need the 64 MiB file) +
#       macrobenchmark (reference profile)
~/workspace/project-neo/sandbox/run-build.sh assembleDebug
```

Gate logs go under `specs/008-phase-2-5-to-2-13-combined/logs/` (create it then), never `/tmp` (it is wiped). The proof report is written once, for 2.4–2.13 together.

## 3. Negative checks (combined gate — inspection greps)

```bash
# SC-5.6: no bucket reference in :feature-torrent
grep -rn "TokenBucket\|ThrottledSource\|SpeedLimiter" feature-torrent/src/ || echo "clean"
# SC-8.3: no USE_EXACT_ALARM request, no direct battery-optimization request
grep -rn "USE_EXACT_ALARM\|REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" app/src/ core-engine/src/ core-runtime/src/ || echo "clean"
# SC-9.3 / SC-10.2 / SC-12.5: no credential value in Room rows, logs, or exports
grep -rn "password\|passwd\|credential" core-data/src/main/ --include="*.kt" | grep -vi "credentialref\|credentialstore" || echo "clean"
# SC-6.3: exactly one host-history table
grep -rn "host_history" core-data/src/main/ | head
# SC-13.1: no hardcoded knob where a tier knob exists (spot-check the read loops + dispatcher)
grep -rn "ByteArray(8 \* 1024)\|newCachedThreadPool" core-engine/src/main/ || echo "clean"
```

## 4. Open on-device rows (not provable here — listed, never claimed)

- UIDT long download, FGS timeout simulation, reboot queue recovery, scheduled-window outcome (Android 14, 15, 16) — 2.8.
- 2.0 spike measurements (UIDT screen-off 30+ min, WorkManager at 02:00 in Doze, exact-alarm → FGS, post-reboot, OEM battery killers) — 2.0/2.8.
- Wi-Fi off/on mid-download, Wi-Fi → mobile switch, captive-portal sign-in — 2.11.
- Reference low-end device calibration (≈2 GB RAM, A53-class): tier knobs, budgets, Macrobenchmark numbers — 2.13.
- Literal expired-link / notification tap-through flows — 2.4 (carried).
- 1 GiB benchmark — carried from 2.1–2.3.
