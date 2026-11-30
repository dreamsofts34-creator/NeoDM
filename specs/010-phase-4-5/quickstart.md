# Quickstart: Phases 4–5 Combined — Browser Module + Extractor Module

**Feature**: `010-phase-4-5` | **Spec**: `spec.md` | **Plan**: `plan.md`

## Workflow rule (owner decisions 2026-11-27 — read first)

Phases 4–5 are built together in per-user-story chunks with **compile checks only**. No unit/harness suite is executed per micro-phase, no per-micro-phase gate is run, and no per-micro-phase `proof.md` is written. Tests are written first per story and compile-checked; they are **executed once, in the combined Phases 4–5 verification pass** (one gate + one proof). Test names attribute failures to their micro-phase. **24-hour deadline (owner, 2026-11-27 ~19:57 PKT):** one final verification run only — no repeated/useless testing; every failure recorded + proof report.

## Prerequisites

- Toolchain: JDK 17 Temurin (`~/.local/jdk17`), Android SDK (`~/Android/sdk`, compileSdk 36), Gradle 8.14.3, env file `~/workspace/project-neo/ANDROID_ENV.sh`.
- Every JVM needs `-Djava.net.preferIPv4Stack=true` (carried by `JAVA_TOOL_OPTIONS`).
- Refresh the truststore before every build: `~/workspace/project-neo/sandbox/refresh-truststore.sh`.
- Stop the host Gradle daemon first if the daemon lock blocks: `./gradlew --stop`.
- Run builds/tests with `~/workspace/project-neo/sandbox/run-build.sh [task...]` (read the quoting trap in `~/AGENTS.md` first: no single/double quotes, backticks, or bare `$` inside the chroot block).
- **NEVER push to GitHub and NEVER run CI** — owner rule: all phases (0–9) complete locally first.

## 1. Compile checks (per micro-phase — the only gate during the build)

After each micro-phase's chunks, all three must pass before the next micro-phase starts:

```bash
~/workspace/project-neo/sandbox/run-build.sh :core-engine:compileDebugKotlin :core-data:compileDebugKotlin :core-network:compileDebugKotlin :core-runtime:compileDebugKotlin :feature-browser:compileDebugKotlin :feature-extractor:compileDebugKotlin :app:compileDebugKotlin
~/workspace/project-neo/sandbox/run-build.sh :core-engine:compileDebugUnitTestKotlin :core-data:compileDebugUnitTestKotlin :core-network:compileDebugUnitTestKotlin :core-runtime:compileDebugUnitTestKotlin :feature-browser:compileDebugUnitTestKotlin :feature-extractor:compileDebugUnitTestKotlin :app:compileDebugUnitTestKotlin
~/workspace/project-neo/sandbox/run-build.sh assembleDebug
```

A compile failure stops the line — the next micro-phase does not start on a red build. Test *code* is compiled by the second command; test *execution* waits for the combined gate (§2). Copy any regenerated schema JSONs into the real tree immediately after generation (the sandbox rsync `--delete` wipes them from the sandbox copy on the next run).

## 2. Combined verification pass (later — NOT run during the build)

One gate + one proof for Phases 4–5, after the full phase. Live gates need a freshly restarted 64 MiB harness + `NEODM_HARNESS_BASE_URL` + `NEODM_HARNESS_FILE_SIZE=67108864`. **Rebuild the harness install from the current tree FIRST** — `~/toolchain-scratch/harness-install/` is a prebuilt snapshot and goes stale the moment a scenario lands (gate 2026-11-28: the Phase 5 `ManifestScenarios`/`SignedPlaylistScenarios` were missing from the install, so every playlist harness test 404'd). Rebuild with `~/workspace/project-neo/sandbox/run-build.sh :harness:installDist`, then copy `harness/build/install/harness/bin` + `lib` from the sandbox copy over `~/toolchain-scratch/harness-install/` and verify with `unzip -l ~/toolchain-scratch/harness-install/lib/harness.jar | grep -i Scenarios`. Harness start (from `~/workspace/project-neo`, `JAVA_HOME=$HOME/.local/jdk17`, `JAVA_TOOL_OPTIONS=-Djava.net.preferIPv4Stack=true`): `~/toolchain-scratch/harness-install/bin/harness --host 0.0.0.0 --file-size 64MiB` — listeners HTTP 18080, HTTPS 18443, h2-only 18444, tls-both 18445 (ports in `harness/.../HarnessConfig.kt`). Kill with `pkill -f "com.dreamsofts.neodm.harness.Main[K]t"`. The harness also binds proxy ports 18031–18034 by default — the gate environment must leave them free. Do NOT trust `sandbox/STATUS.md` for harness commands: it is a Phase 0-era doc and contains none.

```bash
# Unit suites (delta only — the suites named here, not unchanged suites)
~/workspace/project-neo/sandbox/run-build.sh :core-engine:testDebugUnitTest :core-data:testDebugUnitTest :core-network:testDebugUnitTest :core-runtime:testDebugUnitTest :feature-downloads:testDebugUnitTest :feature-browser:testDebugUnitTest :feature-extractor:testDebugUnitTest :automation:testDebugUnitTest :app:testDebugUnitTest :harness:test
# Harness suites, one per micro-phase (test names attribute failures)
#   4.2 BrowserHarnessTest (cookie-gated capture) · 4.3/4.5 SnifferHarnessTest (media pages)
#   4.4 LinkRefreshFlowTest (harness short-expiry) · 4.10 GrabberTest (500-image gallery page)
#   5.2 HlsParserTest + DashParserTest (recorded fixtures) + ManifestScenarios
#   5.3 PlaylistHarnessTest · 5.4 RemuxTest · 5.5 PlaylistHarnessTest SC-5.5 leg (short-expiry playlist; ExtractorLinkRefreshTest is the JVM unit leg) · 5.6 SiteExtractorTest · 5.7 MaintenanceDrillTest
~/workspace/project-neo/sandbox/run-build.sh assembleDebug
```

Gate logs go under `specs/010-phase-4-5/logs/` (create it then), never `/tmp` (it is wiped). The proof report is written once, for Phases 4–5 together.

## 3. What the combined gate does NOT prove (on-device rows — Phase 8.2)

WebView behaviour is never proven by the JVM/harness gate. These SCs are proven on-device in the Phase 8.2 on-device release gate and stay OPEN here (see `logs/open-on-device-rows.md` after T151):

- SC-4.1 (tabs restore after `:browser` kill), SC-4.2 (incognito isolation), SC-4.8 (30 tabs LOW tier), SC-4.9 (50k-history latency), SC-4.10 (web-compat table), SC-4.11 (intent/cert/HTTPS-only), SC-4.12 (bookmark round-trip on device, Autofill), SC-4.13 (reader on 20 sites, lite-mode data), SC-4.14 (500-image gallery smooth on LOW tier), SC-4.15 (release gate), SC-5.3/SC-5.4 (default-player playback).
- The 4.11 release gate (web-compat + perf + chaos) runs on-device; the JVM gate only checks its runner + table shape (T145).

## 4. Negative checks (combined gate — inspection greps)

- No `WebView` reference outside the engine implementation (architecture test T014).
- No parser call bypassing `Extractor` (architecture test T097).
- No cookie/password/key VALUE in Room, logs, or error strings (grep for `cookieRef` value flows + `CredentialRef` misuse).
- No `blob:`/MSE claim in the sniffer panel (panel copy grep).
- No YouTube/NewPipe/yt-dlp/DRM string in the tree (grep; the only mentions are the "decided against" / "not supported" texts).
- No downloaded-executable-code path for site extractors (grep for dex/JS loading in `:feature-extractor`).
- `browser.db` opened only by the `:browser` process (grep for `BrowserDb` usages outside `:feature-browser`).
- No second refresh path / second limiter / second ladder (grep for `LinkRefresher` implementations — exactly two: browser + extractor).
