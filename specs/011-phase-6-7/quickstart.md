# Phase 6–7 — Quickstart

**Feature**: 011-phase-6-7 | **Date**: 2026-11-27

## Workflow rule (owner decision 2026-11-27 — read first)

Full-phase build first, testing after. **No testing after micro-phases** — no unit tests, no harness tests, no gates, no proof per micro-phase. During the build only compile must pass to keep building (compile is part of building, not testing). Testing happens **once**, after the full Phase 6–7 build: one full verification gate + one proof report. Test names attribute failures to their phase (`NiaAdaptiveTest` = 6.1, `McpRelayTest` = 7.4). Delta-only verification per owner rule 2026-11-08. **Local-first, partly overridden (owner 2026-11-29 18:00 PKT):** done work was pushed to the WIP branch `wip/phase-6-7-split-gate` (never to main, no CI on it) on the owner's order to free memory; the final push to main + CI still waits until all phases 0–9 complete locally. Never push to main, never run CI on incomplete work.

## Prerequisites

- Toolchain: JDK 17 Temurin (`~/.local/jdk17`), Android SDK (`~/Android/sdk`, compileSdk 36), Gradle 8.14.3, env file `~/workspace/project-neo/ANDROID_ENV.sh`.
- Refresh the truststore before every build: `~/workspace/project-neo/sandbox/refresh-truststore.sh` (Hatch Egress CA rotates; proxy password rotates — never print proxy credentials in replies or files).
- Stop the host Gradle daemon before sandbox builds (shared `GRADLE_USER_HOME`); `run-build.sh` does this.
- **run-build.sh quoting trap** (see `~/AGENTS.md`): the script nests an outer single-quoted `bash -c '...'` around a double-quoted chroot `bash -c "..."`. Text inside the chroot block must contain no single quotes, no double quotes, no backticks, and no bare `$`.
- Save gate logs under `specs/011-phase-6-7/logs/`, never `/tmp` (`/tmp` is a 512 MB tmpfs and gets wiped).
- Copy any regenerated schema JSON into the real tree immediately after generation (rsync `--delete` wipes generated files from the sandbox copy on the next run).

## 1. Compile checks (per micro-phase — the only gate during the build)

```bash
cd ~/workspace/project-neo
./sandbox/run-build.sh :core-engine:compileDebugKotlin :core-data:compileDebugKotlin :core-network:compileDebugKotlin :core-runtime:compileDebugKotlin :automation:compileDebugKotlin :mcp:compileDebugKotlin :feature-downloads:compileDebugKotlin :feature-browser:compileDebugKotlin :feature-extractor:compileDebugKotlin :feature-torrent:compileDebugKotlin :app:compileDebugKotlin :harness:compileKotlin
./sandbox/run-build.sh :core-engine:compileDebugUnitTestKotlin :core-data:compileDebugUnitTestKotlin :core-network:compileDebugUnitTestKotlin :core-runtime:compileDebugUnitTestKotlin :automation:compileDebugUnitTestKotlin :mcp:compileDebugUnitTestKotlin :feature-downloads:compileDebugUnitTestKotlin :feature-browser:compileDebugUnitTestKotlin :feature-extractor:compileDebugUnitTestKotlin :feature-torrent:compileDebugUnitTestKotlin :app:compileDebugUnitTestKotlin
./sandbox/run-build.sh assembleDebug
```

Record each pass in `logs/compile-<n>.md` (micro-phase tag + BUILD SUCCESSFUL + time). All 11 product modules exist now (`:mcp` included since Chunk 6); the gate used the isolated lane script `sandbox/run-build-lane7c.sh` (same caps: 2048m Gradle daemon / 640m Kotlin daemon) instead of `run-build.sh`.

## 2. Relay setup (for 7.4 — document before the relay phase starts, FR-738)

- Relay codebase: `relay/` (TypeScript + wrangler; Worker entry + one Durable Object per device). It is NOT in the Android tree.
- Development: local Worker + DO via `wrangler dev` / Miniflare (echo first, then pairing, then forwarding).
- Deployment: the Cloudflare account owner, the relay hostname/URL, and the deploy procedure MUST be written here before the relay is deployed. The relay code is BUILT (combined gate 2026-11-29: `npm test` 16/16, `wrangler dev` smoke 9/9, `tsc --noEmit` clean) but **ownership/hostname are still OPEN (FR-738, owner decision pending)** — no deploy until the owner decides.
- Cost: free at Alpha scale within the Workers Free plan limits (100k requests/day, hibernating idle DOs not billed); paid starts at $5/month. Exceeding a free limit fails with an error, never a surprise charge.

## 3. Combined verification pass (later — NOT run during the build)

Live gates need a freshly restarted 64 MiB harness + `NEODM_HARNESS_BASE_URL` + `NEODM_HARNESS_FILE_SIZE=67108864`. Harness start (from `~/toolchain-scratch/harness-install`, `JAVA_HOME=$HOME/.local/jdk17`, `JAVA_TOOL_OPTIONS=-Djava.net.preferIPv4Stack=true`): `./bin/harness --file-size 64MiB` — listeners HTTP 18080, HTTPS 18443, h2-only 18444, tls-both 18445, FTP 18021, proxies 18031–18034. (No `--host` flag — the gate-proven command has none; the banner shows the LAN address.) Kill with `pkill -f "com.dreamsofts.neodm.harness.Main[K]t"` (the `[K]` keeps pkill from matching its own command line) or `ps` + PID kill. The harness also binds proxy ports 18031–18034 by default — the gate environment must leave them free. `RealHarness.reset()` is a no-op — log-grounded assertions must slice to the test's own entries. Restart the harness fresh before full-suite runs. **After every harness restart, copy the fresh `harness-cert.pem` from the harness install dir to the project root and fingerprint-verify it against the live cert (`openssl s_client -connect 127.0.0.1:18445`) — the harness generates a new self-signed cert on every start, and the tests trust the project-root PEM; a stale PEM fails every TLS leg (sc003a/b, FTPS) with a bare TLS_ERROR. This bit the combined gate on 2026-11-29 (PEM from 01:28 vs live cert) and cost a full re-run.**

Unit suites (run once, count from fresh JUnit XMLs — Android modules under `testDebugUnitTest/`, JVM `:harness` under `test/`; check the build log first, never trust stale XMLs):
```bash
./sandbox/run-build.sh :core-engine:testDebugUnitTest :core-data:testDebugUnitTest :core-network:testDebugUnitTest :core-runtime:testDebugUnitTest :feature-downloads:testDebugUnitTest :feature-browser:testDebugUnitTest :feature-extractor:testDebugUnitTest :feature-torrent:testDebugUnitTest :automation:testDebugUnitTest :mcp:testDebugUnitTest :app:testDebugUnitTest :harness:test
```

Harness suites (fresh harness, 64 MiB file): `NiaAdaptiveTest` (6.1), `NiaHealthTest` (6.4), `McpLanTest` (7.2), `McpServerTest` (7.3), `McpRelayTest` (7.4), `McpBrowserTest` (7.6), `McpPermissionsTest` (7.7), `McpAuditTest` (7.8). Test-name → phase mapping is the attribution rule: a failure in `McpRelayTest` is a 7.4 failure, never a generic "MCP failure".

MCP end-to-end (manual, in the gate): MCP Inspector + Claude Code call all 7 tools over the relay; negative tests (wrong token, reused code, gate OFF, category OFF, server off) all refuse; harness dropped/reset-connection scenarios pass. **NOT done in the combined gate 2026-11-29 — no relay deploy exists yet (FR-738 open) and no Inspector run was made; it stays an open on-device/manual row (see §5 / `logs/open-on-device-rows.md`).**

## 4. Negative checks (combined gate — inspection greps)

```bash
# No LLM / cloud / model code in the app
grep -rn "llama\|LiteRT\|Qwen\|openai\|anthropic" --include="*.kt" core-engine core-data core-network core-runtime automation mcp app/src/main | grep -v "MCP SDK\|mcp" || echo "clean"
# No superlative intelligence claim in user-facing copy
grep -rn "world's first\|most intelligent" --include="*.xml" app/src/main/res/ || echo "clean"
# No pacing in the adaptive controller
grep -rn "pacing\|Pacing" --include="*.kt" core-engine/src/main | grep -vi "spacing" || echo "clean"
# No token / credential in logs or Room in plain text
grep -rn "token" --include="*.kt" mcp/src/main | grep -i "log\." || echo "clean"
# Engine never depends on :mcp (FR-046, also enforced by ArchitectureTest)
grep -rn "mcp" --include="*.kts" core-engine/build.gradle.kts || echo "clean"
# No Settings access from MCP
grep -rn "EngineSettings\|Settings" --include="*.kt" mcp/src/main | grep -v "McpSettings\|permission" || echo "clean"
```

## 5. Open on-device rows (not provable here — listed, never claimed)

- Two-phone LAN test (7.2): QR pair → add → pause → remove on a second phone + laptop (Claude Code).
- Real Muse-through-relay test (7.4): Muse in chat pauses/downloads via plain words, on mobile data (NAT, no Wi-Fi).
- Real captive-portal / public-Wi-Fi trusted-network behaviour (7.2).
- 6.1 A/B on a real weak host (not localhost): adaptive vs fixed-32, errors + time.
- 6.4 on a real phone: Doze deferral, Wi-Fi-only behaviour, battery budget.
- 1 GiB benchmark (carried from 2.1/2.2/2.3 — not re-run under delta testing).
- True kill -9 / reboot rows (carried from 2.3 — the MCP server and NIA toggle must both stay OFF after a reboot; never auto-start).
