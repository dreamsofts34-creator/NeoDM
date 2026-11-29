# Lane 7A — Chunk 5–6 design notes (GO re-verification, 2026-11-29 ~01:50 PKT)

Read before writing Chunk 5/6 code. All facts re-grepped at GO (plan line numbers are
stale; the Phase 3+4 gate + Phase 5 gate edited the tree).

## Start gate (brief): Chunk 1 (T009–T016) compile-green first

- At GO check (~01:35 PKT): `MIGRATION_4_5` present (`Migrations.kt:238`), all 6 keys
  present with interface + impl accessors (`EngineSettings.kt:131-162` / `425-461`,
  defaults: `mcp_enabled` false, `mcp_auto_off_minutes` 30 clamped 5–480,
  `ai_perm_*` false, `mcp_last_pairing_at` null). **NOT yet green**: no `5.json`,
  no Chunk 1 compile log (`logs/chunk1-main.log` exists but is stuck at
  "Calculating task graph", no BUILD SUCCESSFUL). Poll script
  `logs/lane-7a-gate-poll.sh` running (300 s interval, 36 iters).
- Lane 6 Chunk 0 docs landed (`harness-inventory.md`, `settings-keys.md`,
  `qr-license-check.md`, `relay-facts.md`, `filename-test-set.md`,
  `duplicate-matrix.md`, `health-probe-budget.md`).

## T002 spike — DONE (logs/mcp-sdk-spike.md)

**PASS, pin `kotlin-sdk-server-jvm:0.16.0` + Ktor CIO 3.6.0.** Runtime-proven on JVM:
initialize 200 + session id, tools/list, tools/call ping→pong, echo→echoed,
forged Host→403, forged Origin→403. SDK validates BOTH Host and Origin.
Findings: (1) **serialization 1.9.0 → 1.11.0 lift is forced by resolution**
(catalog decision for the parent; journal compat proven at the T056/T061 gate,
not assumed); (2) Ktor 3.5.2 → 3.6.0 lift, no conflict; (3) with custom
`allowedHosts`, `allowedOrigins = null` SKIPS origin validation — the LAN server
must pass explicit `allowedOrigins`; (4) Android-target runtime (DEX/R8) is NOT
proven by the spike — proven at the T056/T061 `assembleDebug` gate.

## Chunk 5 (7.1, T046–T052) — design

- **T048 verify-only**: `DownloadCommands` exists complete — 7 commands + `observeBranch`
  + `probe` (`automation/.../DownloadCommands.kt:40-89`), `DefaultDownloadCommands`
  implemented, `DownloadCommandsModule` provides it. `startQueue`/`stopQueue` are
  queue-promotion control by design (KDoc lines 26–35) — no engine method, correct.
- **T046 missing legs** (existing `DownloadCommandsTest` has 7–8 happy-path tests only:
  probe/add/remove-unknown/remove-pause-first/remove-deleteFiles/startQueue/stopQueue):
  schema-validation failure (malformed URL, bad args), gate-OFF refusal (external
  closed, UI allowed), magnet/`.torrent` → "support nahi", `list` happy path if absent.
- **FR-706 gap (found at GO)**: NO magnet/`.torrent` handling exists anywhere in
  `core-engine` or `:automation` main sources (grep, 2026-11-29). The rejection
  lands in Chunk 5 as schema validation: `add_download` args with a `magnet:` scheme
  or a `.torrent` URL are refused with the literal "support nahi" error BEFORE any
  engine call (contract §6.2). No engine change.
- **T049 `CommandSchema.kt` approach (no new dep)**: `@Serializable` argument DTOs
  per command (`ListDownloadsArgs`, `AddDownloadArgs`, `PauseDownloadArgs`,
  `ResumeDownloadArgs`, `RemoveDownloadArgs`, `StartQueueArgs`, `StopQueueArgs`) in
  `:automation`; schemas are `JsonObject`s GENERATED from the DTOs' `serialDescriptor`
  (properties, types, required) by a small generator in `CommandSchema.kt` — so a
  schema change without a code change is impossible by construction (contract §6.2).
  `validate(tool, argsJson)` checks required fields + types + URL shape + the
  magnet/`.torrent` rule, and runs before any engine call (the registry calls it
  first, T058). A test asserts each generated schema against its DTO (drift fails).
- **T050 `AutomationGate.kt`**: a decorator on the EXTERNAL path only — it wraps
  `DownloadCommands` for MCP/registry callers and reads the same `mcp_enabled` master
  switch as the server (D7-13; KDoc records the mapping). Gate OFF → external calls
  refused with a reason; UI local calls call `DownloadCommands` directly and are
  never gated (contract §6.4). Default OFF (key default false).
- **T051 no engine change**: the Phase 3 queue API already provides start/stop
  (via `DefaultDownloadCommands.startQueue/stopQueue`); the task's own fallback
  branch applies. Record in the T051 log; do NOT add `DownloadEngine.startQueue/stopQueue`.
- **T047 UI-routing test**: `app/src/test` — UI write-actions call `DownloadCommands`;
  reads come from repositories (code-inspection + fake-command assertion).

## Chunk 6 (7.3 + 7.2, T053–T061) — design

- **T056 `:mcp` module**: Android library module (`mcp/build.gradle.kts`,
  `settings.gradle.kts` include, `McpModule.kt` Hilt). Deps: `kotlin-sdk-server-jvm`
  0.16.0, `ktor-server-cio` 3.6.0, `ktor-server-content-negotiation` 3.6.0,
  `ktor-server-sse` 3.6.0 (installed by `mcpStreamableHttp`), `:automation`,
  `:core-data` (EngineSettings + Chunk 1 DAOs), `:core-runtime`. NOT `:core-engine`
  (registry calls `DownloadCommands`, never the engine — FR-046 safe). Catalog: add
  `mcp-sdk = "0.16.0"` + library entries; serialization resolves to 1.11.0 (see spike).
- **Port (owner-delegated decision — the spec fixes NO port)**: fixed port **3000**
  (MCP ecosystem default; Inspector + `mcp-remote` defaults; ≥1024 so no privilege
  needed; memorable for the pairing link/QR). mDNS advertises the same port.
- **T057 `McpServer.kt`**: `embeddedServer(CIO, host = <LAN IP>, port = 3000)` +
  `mcpStreamableHttp { Server(...) }` (spike-proven shape). Default OFF; auto-off
  timer from `mcp_auto_off_minutes` (default 30); off on screen-off; app-open only
  (no `specialUse` FGS); mDNS advertisement via `NsdManager` (re-bind + re-advertise
  on Wi-Fi switch; clients re-resolve via mDNS). Server factory creates one `Server`
  per session from the shared registry.
- **T058 `McpToolRegistry.kt`**: tool name → `CommandSchema.validate` → permission
  gate → `DownloadCommands` call → audit log. NEVER calls a command directly.
  Seam interfaces defined HERE (Chunk 6), implemented by Lane 7B (Chunk 7):
  `PermissionGate` (interface, `check(tool, category): PermissionDecision`) and
  `AuditLogger` (interface, `log(tool, argsRedacted, outcome)`) in `:mcp`.
  7B adds the implementations + wiring; record the seam names in the Chunk 6
  compile log so 7B implements against them (do not let 7B invent parallel names).
  `list_downloads` result ALSO carries total speed + free disk (spec line 174):
  total speed = sum of live per-download rates from `DownloadCommands.list()`;
  free disk = primary shared storage available bytes via `StatFs`
  (`Environment.getExternalStorageDirectory()`).
- **T059 `LanTransport.kt`**: Ktor CIO HTTPS server, private-LAN bind only.
  Self-signed cert via `ktor-network-tls-certificates` (already in catalog):
  generate once, persist the keystore in app-private storage, load on start;
  SHA-256 fingerprint shown in the pairing UX. **Trusted-network rule
  (owner-delegated, implementable with targetSdk-36 APIs)**: bind iff Wi-Fi
  transport + RFC1918 private IPv4 + NOT a captive portal
  (`NET_CAPABILITY_CAPTIVE_PORTAL`); captive-portal / non-private / non-Wi-Fi →
  NO bind + clear in-app explanation. Known limitation (record in compile log +
  T100 handoffs): open Wi-Fi WITHOUT a portal cannot be distinguished from home
  Wi-Fi by any targetSdk-36 API — the pairing token + HTTPS + fingerprint still
  protect the endpoint. `ACCESS_LOCAL_NETWORK` does not exist at targetSdk 36 —
  the T054 leg asserts the fail-closed path exists (per plan §8 Q7), not the
  permission itself.
- **T060 `mcp-clients.md`** (assets): Claude Code (`--transport http`), Cursor,
  MCP Inspector verified; Claude.ai/Desktop cannot connect (cloud connectors,
  private IP unreachable); `mcp-remote` stdio bridge documented; TLS two-mode
  guide (HTTPS + CA / `NODE_EXTRA_CA_CERTS`, or opt-in LAN-only HTTP + token with
  warning). **TLS mode decision**: v1.2 ships mode (a) HTTPS + self-signed cert +
  fingerprint (the server is HTTPS by construction); mode (b) is documented as
  opt-in in the guide, not a second server build.
- **T053–T055 tests**: `McpServerTest` (`/mcp` serves Streamable HTTP, 7 tools
  typed results, OFF → refused, forged Origin/Host rejected, auto-off, screen-off,
  mDNS present, TLS two modes), `McpLanTest` (private bind only, trusted-network
  rule, unpaired sees no list, remote caps = 7 tools + total speed + free disk,
  `ACCESS_LOCAL_NETWORK` fail-closed leg per above), guide content test.

## Shared files (do not collide with sibling lanes)

- `gradle/libs.versions.toml`: add `mcp-sdk`, `ktor-server-cio`,
  `ktor-server-content-negotiation`, `ktor-server-sse` refs + libraries. Nothing else.
- `settings.gradle.kts`: add `include(":mcp")` once (T056).
- `app/.../AppModule.kt`: append-only MCP bindings (server host wiring in Chunk 6
  compile gate). Never rewrite; the gate fixed Dns wiring here — re-read at GO.
- Isolated build script: `sandbox/run-build-lane7a.sh` (copy of `run-build-4b.sh`,
  private copy `sandbox-test-7a` + private Gradle home `gradle-home-7a`, caps
  1280m daemon / 640m Kotlin daemon, `--max-workers=1`).
