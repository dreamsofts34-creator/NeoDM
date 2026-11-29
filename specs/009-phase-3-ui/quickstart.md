# Quickstart — Phase 3: App Shell, Downloads UI, Queues, Scheduler

## 1. Workflow rule (owner decision 2026-11-27)

**Full-phase build first, testing after. NO testing after micro-phases at all** — no unit tests, no harness tests, no gates, no proof per micro-phase. During build, only **compile** must pass to keep building (compile is part of building, not testing). Testing happens **once**, after the full phase build: one full verification gate + one proof report.

- Writing test files IS building (tasks.md: tests written now, executed in the combined gate — compile-check only).
- UI tests run under **Robolectric in `src/test` (JVM)** — no emulator exists in the sandbox, so no `androidTest` (instrumented) test is added in this spec.
- **Local verification only**: every JVM needs `-Djava.net.preferIPv4Stack=true` (`JAVA_TOOL_OPTIONS` carries it); refresh the truststore before every build; stop the host Gradle daemon first if the daemon lock blocks.
- **NEVER push to GitHub and NEVER run CI** — owner rule: all phases (0–9) complete locally first.

## 2. Compile checks (the only checks during the build)

Per chunk, from `~/workspace/project-neo`, via the sandbox:

```bash
~/workspace/project-neo/sandbox/refresh-truststore.sh
~/workspace/project-neo/sandbox/run-build.sh :feature-downloads:compileDebugKotlin :feature-downloads:compileDebugUnitTestKotlin :app:compileDebugKotlin :app:compileDebugUnitTestKotlin :automation:compileDebugKotlin :automation:compileDebugUnitTestKotlin :core-engine:compileDebugKotlin :core-engine:compileDebugUnitTestKotlin :core-data:compileDebugKotlin :core-data:compileDebugUnitTestKotlin :core-network:compileDebugKotlin :core-runtime:compileDebugKotlin assembleDebug
```

Record each chunk's result in `specs/009-phase-3-ui/logs/compile-3-<n>.md` (task IDs covered, BUILD SUCCESSFUL / FAILED, failures fixed properly with the cause).

**Baseline first (T001)**: run the same command on the untouched tree and record the result in `specs/009-phase-3-ui/logs/baseline.md` before any code changes.

## 3. The combined verification pass (runs ONCE, after the full phase build)

### 3.1 Harness (needed by 3.3/3.4/3.6/3.14 engine legs)

Start from `~/workspace/project-neo` (so `harness-cert.pem` lands at the project root), with `JAVA_HOME=$HOME/.local/jdk17` and `JAVA_TOOL_OPTIONS=-Djava.net.preferIPv4Stack=true`:

```bash
~/toolchain-scratch/harness-install/bin/harness --host 0.0.0.0 --file-size 64MiB
```

Listeners: HTTP 18080, HTTPS 18443, h2-only 18444, tls-both 18445; FTP 18021; proxies 18031–18034 (must stay free). Check `GET http://127.0.0.1:18080/__harness/connections` returns 200. Kill with `pkill -f "com.dreamsofts.neodm.harness.Main[K]t"` (bracket trick — a plain pattern self-matches the shell). **Freshly restart the harness before the full gate** — first-request counters + request-log accumulation poison later suites otherwise.

### 3.2 Suites (each run once, in this order)

```bash
# 1. Unit suites (all modules, incl. Robolectric UI tests in src/test)
# Combined Phase 3+4 gate (T107 verification 2026-11-28): the original
# 009 list omitted the Phase 4 suites — the gate runs all ten, in one
# --continue invocation, fresh harness first (spec 010 quickstart §3
# is the Phase 4 authority for the browser/extractor legs).
~/workspace/project-neo/sandbox/run-build.sh :core-engine:testDebugUnitTest :core-data:testDebugUnitTest :core-network:testDebugUnitTest :core-runtime:testDebugUnitTest :feature-downloads:testDebugUnitTest :feature-browser:testDebugUnitTest :feature-extractor:testDebugUnitTest :automation:testDebugUnitTest :app:testDebugUnitTest :harness:test
# 2. Harness suites (engine legs)
~/workspace/project-neo/sandbox/run-build.sh :core-engine:testDebugUnitTest --tests "*QueueHarnessTest*" --tests "*PowerFeaturesTest*" :core-data:testDebugUnitTest --tests "*FtsSearchTest*"
# 3. Lint + assembles
~/workspace/project-neo/sandbox/run-build.sh :app:lintDebug assembleDebug
```

Gate env: `NEODM_HARNESS_BASE_URL` + `NEODM_HARNESS_FILE_SIZE=67108864` — a fake-default run makes real-harness tests fail/timeout and tells you nothing.

### 3.3 Negative greps (run before the proof)

```bash
# No UI file imports the engine or Room write paths directly (FR-3.8-07/08)
grep -rn "core.engine\|core.data" feature-downloads/src/main/java --include="*.kt" | grep -v "repositories\." || true
# No clipboard read while backgrounded; no background clipboard anywhere (FR-3.12-03)
grep -rn "ClipboardManager\|getPrimaryClip" app/src/main/java feature-downloads/src/main/java --include="*.kt" || true
# No ignored-battery-optimizations request (FR-3.9-05)
grep -rn "REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" . --include="*.kt" --include="*.xml" || true
# No hardcoded left/right layout (FR-3.13-02)
grep -rn "Gravity.LEFT\|Gravity.RIGHT\|alignment.*left\|alignment.*right" feature-downloads/src/main/java app/src/main/java --include="*.kt" || true
# No credential value in a Room row or a log line (FR-3.6-06)
grep -rni "password\|secret" core-data/src/main/java/com/dreamsofts/neodm/data/DownloadEntity.kt feature-downloads/src/main/java --include="*.kt" | grep -v "CredentialRef\|password field" || true
```

## 4. Open on-device rows (never claimed from the sandbox)

Recorded in `logs/open-on-device-rows.md` (T109). The gate never claims: overnight scheduler windows; TalkBack on a real device; QS tile + Glance widget on a real device; 1 GiB benchmark; reference-device calibration for SC-3.3.3 (notification tick) / SC-3.10.1 (FTS <200 ms at 5,000 rows) / SC-3.5.2 (data-cap accounting); the 2.0 spike measurements carried from spec 008.

## 5. Deliverables

- One proof report: `specs/009-phase-3-ui/proof.md` (per-SC results, test counts, on-device rows, open items).
- `tasks.md` checkboxes updated to the gate's verdict (112/112 when green, with any failure recorded, never hidden).
