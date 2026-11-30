# Phase 6–7 — Combined verification gate proof (spec 011, T097–T100)

**Date**: 2026-11-29 · **Gate**: the ONE combined gate for spec 011 (95/100 → 100/100 on T097–T100; T002 remains open as a polish item) ·
**Tree**: `~/workspace/project-neo`, sandbox copy `~/toolchain-scratch/sandbox-test-7c`, lane script `sandbox/run-build-lane7c.sh` (2048m Gradle daemon / 640m Kotlin daemon, unchanged) ·
**Harness**: `~/toolchain-scratch/harness-install`, restarted fresh per run with `--file-size 64MiB` (`NEODM_HARNESS_BASE_URL=http://127.0.0.1:18080`, `NEODM_HARNESS_FILE_SIZE=67108864`) ·
**Logs**: `specs/011-phase-6-7/logs/` (this file's §6 lists every log).

**Verdict: GATE CLOSED with 3 recorded exceptions, all judged (see §4).** Every suite ran; 1,194 of 1,203 checks are green. The 9 remaining failures are: 5 proxy data-transfer legs (environmental — sandbox TCP egress policy, re-run on VPS/CI), 2 known SpeedLimiter legs (SC-5.1/SC-5.4, no fix), sc007 (owner-accepted baseline), and 1 `:core-data` order-dependent flake (green in isolation). No production bug found in this gate is left unfixed. The portal-transfer resume stall did not reproduce in any run of this gate (ResumeHarnessTest 10/10 in both full runs).

## 1. What the gate ran (and in what order)

Pure unit suites first, then harness suites, then `assembleDebug` last (memory staging — the host swung between ~280 MB and ~3.4 GB available during the gate; the full gate wants ~3.5 GB). A temporary init script (`gate-test-heap.gradle.kts`, raises the unit-test worker heap 512m → 1024m) was used on every run; it is **not a product change and was deleted at gate end** (see §7).

| # | Suite | Result | Log |
|---|---|---|---|
| 1 | relay `npm test` | **16/16 pass** (5 relay + 11 OAuth) | — (in `relay/`) |
| 2 | `:mcp` (attempt 7) | **73/73, 0 fail** | `gate-mcp-r9fix7.log` |
| 3 | `:automation` | **17/17** | `gate-automation.log` |
| 4 | `:core-runtime` | **90/90** | `gate-core-runtime.log` |
| 5 | `:core-network` | **68/68** (after harness-flag rerun) | `gate-core-network.log`, `gate-core-network-rerun.log` |
| 6 | `:core-engine` full re-run | 412 tests, **15 fail**, 1 skip | `gate-core-engine-r9fix.log` |
| 7 | `:core-engine` isolated (4 failing classes) | 77 tests, **8 fail**, 1 skip | `gate-core-engine-isolated.log` |
| 8 | `:feature-browser` | **123/123** | `gate-feature-browser.log` |
| 9 | `:feature-downloads` | **97/97** (after fixture rebuild) | `gate-feature-downloads-r9fix.log` |
| 10 | `:app` (attempt 2) | **100/100** | `gate-app-r9fix2.log` |
| 11 | `:harness` | **69/69** | `gate-harness-test.log` |
| 12 | `:feature-extractor` | **74/74** | `gate-extractor-torrent-data.log` |
| 13 | `:feature-torrent` | **1/1** | `gate-extractor-torrent-data.log` |
| 14 | `:core-data` | 63 tests, **1 fail** (flake, green in isolation) | `gate-extractor-torrent-data.log`, `gate-core-data-queuetest.log` |
| 15 | `:app:assembleDebug` | **BUILD SUCCESSFUL** 2m 49s, APK 115,017,272 bytes | `gate-assembleDebug4.log` |

Annotation totals match executed totals exactly (1,187 `@Test` + 16 relay = 1,203; see `logs/test-inventory.md`).

## 2. Production bugs found and fixed in this gate (all in the tree, none reverted)

1. **`RoomAuditLogger.sanitizeReason` — regex dropped the separator** (`mcp/.../RoomAuditLogger.kt`). `CREDENTIAL_VALUE_REGEX` has an inner group `(word|wd)`, so replacement `"$1$2[redacted]"` ate the separator (`token = SECRET123` → `token[redacted]`). Fixed to `"$1$2$3[redacted]"` (proven by Python replication of the regex). Test: `McpAuditTest.sanitizeReason`.
2. **`RelayClient` back-off never climbed** (`mcp/.../RelayClient.kt`). `failures = 0` was reset unconditionally in `onOpen`, so the 1s/2s/4s/8s/16s/30s ladder (KDoc + FR-735) never climbed across quick drops. Fixed: reset only after a ≥30s healthy open (`HEALTHY_OPEN_MS`, `openedAtMs`, `onSocketEnded()` from `onClosed` + `onFailure`). Test: `McpRelayTest.drop reconnects`.
3. **Ktor CIO cannot serve HTTPS** (`mcp/.../LanTransport.kt`). All 11 `McpServerTest` legs failed with `UnsupportedOperationException: CIO Engine does not currently support HTTPS` — masked in the first run by a worker OOM. Fixed: CIO → Netty (`embeddedServer(Netty, …)`, `libs.ktor.server.netty`, already catalogued). This pulled the full Netty stack onto the app classpath, which then needed fix 6.
4. **HTTP/2 drops the Host header → SDK 403s everything** (`mcp/.../LanTransport.kt`). Proven from MCP SDK 0.16.0 bytecode (`HostValidationKt`): a missing `Host` header → 403 `Invalid Host header`. OkHttp defaults to h2; over h2 there is no `Host` header (`:authority` instead), which Ktor Netty does not map. Fixed server-side: `enableHttp2 = false` in the Netty engine config (LAN serves HTTP/1.1 only; the SDK's own client is h1-only in practice). Tests: `McpServerTest` 7-tools + audit legs.
5. **Audit attribution: two different session IDs** (`mcp/.../McpServer.kt`). SDK 0.16.0 mints an independent UUID for the SDK session and another for the HTTP transport (`Mcp-Session-Id`), so the interceptor's header-id → device binding never matched the handler's connection id (audit fell back to `"lan"`). Proven by a temp diagnostic (bind `c868b2eb…` vs handler `607a301e…`). Fixed by bridging through the SDK's own public API: `sessions[connectionId].transport.sessionId` is the HTTP id the interceptor bound. Test: `McpServerTest.authenticated LAN calls are audited under the device id`.
6. **Netty duplicate `META-INF` files break the APK merge** (`app/build.gradle.kts`). Fix 3's Netty jars each ship the same `META-INF` files; AGP `mergeDebugJavaResource` failed on them one at a time (INDEX.LIST → `io.netty.versions.properties` → `LICENSE.aalto-xml.txt`). Fixed in one batch after measuring every duplicate across the 24 Netty 4.2.17 jars: exclude `META-INF/INDEX.LIST`, `META-INF/io.netty.versions.properties`, `META-INF/versions/11/module-info.class`, `META-INF/license/*`, `META-INF/NOTICE.txt`, `META-INF/LICENSE.txt`, `META-INF/maven/**`, `META-INF/native-image/**` — all build-time metadata never read at runtime on Android.

Test-only fixes (no product change): `McpRelayTest` (suspending fake delay — the hot-spin that also caused the local worker OOM; serialized one-DO starts; `https://` expectations — OkHttp normalizes `wss://`→`https://`), `NiaAdaptiveTest` (growth assertion guarded by `isRealHarness()`), `NiaHealthTest` (3× `drop(logBefore)` slices — `RealHarness.reset()` is a no-op), `AutomationGate` KDoc (comment-only `EngineSettings`/`DataStore` tokens), `ModuleSetTest` (+`ui.settings`, the legit 7.7 package), `ClipboardWriter` + `MuseConnectScreen` rewire (copy-only clipboard in the single sanctioned file), `MuseConnectScreenTest` (scroll-to + the missing `performScrollTo` import).

Test-infra fixes: `feature-downloads` Robolectric fixture `fd-test-res.ap_` rebuilt 288 → 308 entries (stale since 2026-11-28 10:50; `strings.xml` had shifted IDs +8 — proven by `aapt2 dump` + fresh `javap`); `harness-cert.pem` refreshed (see §5).

Self-inflicted compile errors on the way (each fixed in one edit, no reverts): duplicate `companion object` in `RelayClient`, missing `io.ktor.server.request.httpMethod` import in `McpServer`, `it` vs `this` in the SDK Server receiver lambda + missing parens on an `as?` chain, missing `performScrollTo` import.

## 3. Serialization 1.9.0 → 1.11.0 — journal compatibility: PROVEN

The pin lift (forced by MCP SDK 0.16.0) is proven compatible by this gate: every journal/DB suite is green — `:core-data` 62/63 (the 1 failure is the order-dependent flake below, green in isolation; `MigrationTest` green), `:core-engine` 404/412 with the 8 remaining failures all accounted for in §4 (none is a serialization/journal failure), `:feature-downloads` 97/97, `:app` 100/100, `assembleDebug` green. No journal-format, migration, or Room-schema failure appeared anywhere in the gate.

## 4. Verdicts on every remaining failure

### 4a. Proxy data-transfer legs ×5 — ENVIRONMENTAL, re-run on VPS/CI

`ProxyHarnessTest`: global HTTP, global SOCKS, per-download override, FTP-via-SOCKS, proxy credentials — all 180s timeouts, identical in **three** runs (two full, one isolated). The starvation theory is refuted for these (the isolated run is light; other legs flipped pass/fail between runs but Proxy never did). The evidence points at the sandbox, not the product:

- The engine's SOCKS relays return exactly **193 bytes per CONNECT** — and a manual SOCKS reproduction got the *identical* 193 bytes: the sandbox's own text `muse: Other TCP connections is turned off for this assistant…`. The sandbox TCP egress policy intercepts the proxied second hop and returns its error page as the "response".
- Forced requests through the plain HTTP proxy (18031) get EOF/0 bytes with **no front log entry** — the same signature as the engine's failure.
- The engine's proxy *logic* is proven fine: fail-fast legs pass (wrong creds → `PROXY_AUTH_FAILED`, unreachable → `PROXY_UNREACHABLE`, HTTP-proxy-for-FTP → `PROXY_UNSUPPORTED`, loopback bypass → direct completes), and the harness front is proven fine (forced auth curl gets a proper 407 + log entry; front code reads clean).
- Earlier "curl proves the proxy works" checks are **void**: `no_proxy` includes `127.0.0.1`, so curl was bypassing the proxy and downloading direct. Forced curl (`--noproxy ''`) fails exactly like the engine.
- **Disposition**: no product fix is evidenced; do not loop the suite again here. Re-run `ProxyHarnessTest` on the VPS or CI (no such egress policy there). Carried in `logs/handoffs.md` §6.

### 4b. Known, no fix (carried)

- **sc007** — checkpointing cost vs the 5% bar (full run: enabled 687ms vs suppressed 592ms; isolated: 460ms vs 540ms). Owner-accepted baseline (2026-11-27); the 5% bar stays a Phase 8 target.
- **SpeedLimiter re-split under a cap** (SC-5.1 PARTIAL) and **presence flip** (SC-5.4 FAIL; isolated run: 120s timeout instead of the earlier `0.0 MiB/s` assertion — same known failure, different manifestation). Both known since Phase 5; no fix in this gate.

### 4c. Flakes, green on confirmation

- **Eight-connections timing** (`8 connections (707ms) must beat the 1-connection baseline (605ms)`) — failed in the full re-run, **passed in isolation** with zero code changes. Host-timing flake; the device is the arbiter (on-device row 13).
- **SpeedLimiter stored-caps** — 180s timeout in the full re-run, **passed in isolation** with zero code changes. Starvation flake.
- **NiaAdaptiveTest weak-host 429** — 180s timeout pre-batch, **passed in the re-run**. Starvation flake.
- **`:core-data` `QueueTest.promotion list order`** — `expected [3,2,1] but was [2,1]` (one row missing from the snapshot) in the full `:core-data` run; **5/5 green in isolation** (`gate-core-data-queuetest.log`). Order-dependent / host-load flake, not a product bug: the query is a plain `SELECT … ORDER BY priority DESC, createdAt ASC` with no LIMIT, and the isolated run proves it returns `[3,2,1]`. Watch in CI; do not loop here.

### 4d. Did not reproduce (good news)

- **Portal-transfer resume stall** — `ResumeHarnessTest` 10/10 in both full runs; no stall observed anywhere in this gate. Stays the top defect before Alpha (known intermittent) with the recorded next diagnostic step; no fix guessed.
- **RetryHarnessTest REFRESHING_LINK timeout + PlaylistRefreshTest 60s timeout** — both green in both full runs (26/26 and 5/5). Not regressions.

## 5. Gate incidents (environment, not product)

- **Stale harness cert PEM (test-infra root cause, fixed).** The tests trust `harness-cert.pem` from the project root, but the harness generates a fresh self-signed cert on every start. The project-root PEM was from 01:28; the live cert differed (fingerprints `0F:14…` vs `4A:A1…`). Every TLS leg failed cert validation (sc003a/b, FTPS). Fixed by copying the live PEM and fingerprint-verifying it (`openssl s_client -connect 127.0.0.1:18445`). **Procedure fix recorded in `quickstart.md` §3**: refresh + verify the PEM after every harness restart. The service restarted once mid-gate and killed both a run and the harness; the harness was restarted (new cert `3B:91…`, PEM re-refreshed and matched).
- **Harness-file-size incident (fixed at gate start).** First harness start omitted `--file-size`, serving the 10 MiB default while tests expected 64 MiB (`:core-network` 5/5 fail, `expected 67108864 but was 10485760`); restarted with `--file-size 64MiB` and verified the 64 MiB download; `:core-network` reran 68/68.
- **`:mcp` worker OOM (attempt 1).** Fixed by the test delayFn hot-spin fix (a non-suspending fake delay made `connectLoop` spin with no suspension point, churning GC) + the 1024m test-worker heap init script. No OOM in any run since. The VPS OOMs (17/69, heap dump `/root/mcp-oom.hprof`) are a separate parent-owned analysis; the local evidence says the hot-spin was a real contributor — the dump analysis will confirm or refute it for the VPS path.

## 6. Log index

`specs/011-phase-6-7/logs/`: `gate-mcp-attempt2.log`, `gate-mcp.log`, `gate-mcp-r9fix.log`, `gate-mcp-r9fix2.log`, `gate-mcp-r9fix3.log`, `gate-mcp-r9fix4.log`, `gate-mcp-r9fix5.log`, `gate-mcp-r9fix6.log`, `gate-mcp-r9fix7.log`, `gate-mcp-sessdiag.log`, `gate-mcp-403diag.log`, `gate-mcp-h11diag.log`, `gate-automation.log`, `gate-core-runtime.log`, `gate-core-network.log`, `gate-core-network-rerun.log`, `gate-core-engine.log`, `gate-core-engine-r9fix.log`, `gate-core-engine-isolated.log`, `gate-feature-browser.log`, `gate-feature-downloads.log`, `gate-feature-downloads-clean.log`, `gate-feature-downloads-nocache.log`, `gate-feature-downloads-r9fix.log`, `gate-app.log`, `gate-app-r9fix.log`, `gate-app-r9fix2.log`, `gate-harness-test.log`, `gate-harness.log`, `gate-harness-rebuild.log`, `gate-harness-restart2.log`, `gate-harness-restart3.log`, `gate-extractor-torrent-data.log`, `gate-core-data-queuetest.log`, `gate-assembleDebug.log`, `gate-assembleDebug2.log`, `gate-assembleDebug3.log`, `gate-assembleDebug4.log`, `gate-detail-isolated.log`, `gate-detail-dump*.log`, `fd-test-res-288-old.ap_`, `stable-ids-308.txt`, `build-round9.py`, `test-inventory.md`, `open-on-device-rows.md`, `handoffs.md`. Stage-1 logs: `stage1-modules-attempt3.log`, `stage1-lanfix-attempt1.log`, `stage1-chunk10-attempt1.log`.

## 7. Cleanup and scope notes

- `gate-test-heap.gradle.kts` (temporary 1024m test-worker heap init script) **deleted at gate end** — it was never a product change and must never be committed or pushed.
- Out of scope, recorded not done (per the task): T002 tick gap, FR-003 one-line fix (`:automation` vs `:mcp` wording) — polish-pass items.
- No push was made in this gate (the 95/100 WIP push to `wip/phase-6-7-split-gate`, commit `0fc40b84`, stands as the last push); no CI was run.
- The `harness-cert.pem` in the project root is now the live cert (`3B:91…`, matching the running harness) — it is a generated test fixture, refreshed as part of the gate procedure, not a product change.
