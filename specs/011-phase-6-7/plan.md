# Phase 6–7 — Plan

**Branch**: `011-phase-6-7` | **Date**: 2026-11-27 | **Spec**: `specs/011-phase-6-7/spec.md`

**Input**: combined spec for Phase 6 NIA (6.1–6.4 + toggle) and Phase 7 MCP (7.1–7.4 + relay + OAuth bridge, separable).

## Summary

Build NIA — the on-device adaptive intelligence (toggle-gated, deterministic algorithms + on-device learning, no LLM, no cloud) — then MCP — the Muse-connect surface (one MCP server, two transports: LAN direct + Cloudflare relay). Phase 6 adds: the `nia_enabled` toggle, the 6.1 live marginal-gain controller (read-only on `host_history`), the 6.2 rules-based name/folder suggester, the 6.3 `hash_index` duplicate check, and the 6.4 dead-link health worker. Phase 7 adds: `DownloadCommands` in `:automation`, the `:mcp` module (MCP server, relay WS client, pairing, tool registry, permission checks, audit log, LAN transport), the Cloudflare relay (Worker + DOs), the pairing UI, four browser tools, three permission categories, the audit log, and (separable) the ChatGPT OAuth bridge. One Room migration (v3→v4: `hash_index`, `paired_devices`, `audit_log`) and seven new `EngineSettings` keys. Release: v1.0 = 6.2 + 6.3; v1.1 = 6.1 + 6.4; v1.2 = Phase 7.

## Technical Context

- **Language/Version**: Kotlin 2.4.21, JDK 17, AGP 9.5.3, compileSdk 36, minSdk 29, targetSdk 36 (unchanged).
- **Primary Dependencies**
  - `:core-engine` — 6.1 adaptive controller in the planner; `DownloadCommands` consumes `DownloadEngine` + repositories.
  - `:core-data` — v3→v4 migration (`hash_index`, `paired_devices`, `audit_log`); 7 new `EngineSettings` keys; `host_history` read-only reuse.
  - `:core-network` — 6.4 probe client reuse (`GET Range: bytes=0-0`); OkHttp `newWebSocket` for the relay WS client (already a dependency, zero new deps).
  - `:core-runtime` — `CredentialRef`/`CredentialStore` for token refs; `DeviceSignals`/`NetworkPolicy` consumed by 6.4 (Wi-Fi-only) and 7.2 (trusted network).
  - `:automation` — `DownloadCommands` (7.1) + JSON Schemas (code-generated). Was a placeholder shell; now the tool layer.
  - `:mcp` — NEW module (7.2–7.9): MCP server (Kotlin MCP SDK + Ktor CIO), relay WS client, pairing, tool registry, permission checks, audit log, LAN transport.
  - `:feature-browser` — 7.6 drives `BrowserEngine` (Phase 4/5 artefact; tools refuse cleanly until it exists).
  - `:app` — Settings UI (NIA toggle, AI-access section, "Connect to Muse", audit-log view, privacy note), pairing UI, first-run onboarding offer.
  - **New dependencies**: Kotlin MCP SDK (server artifact, pinned after the 1-day spike — pre-1.0, quarterly review); Ktor CIO client/server (already in the catalog for the harness server; the client artifact is new to the app); ZXing or equivalent QR generation (verify licence Apache-2.0/MIT at implement time; if the pin fails, record the alternative). Nothing else new — no LLM, no ML model, no cloud SDK.
- **Storage**: one migration v3→v4 (three new tables, no column changes to existing tables); 7 new DataStore keys (`nia_enabled`, `mcp_enabled`, `mcp_auto_off_minutes`, `ai_perm_downloads`, `ai_perm_queue`, `ai_perm_browser`, plus `mcp_last_pairing_at` — see data-model.md §1.5).
- **Testing**: tests-first, compile-checked only during the build, execution in the one combined gate; test names attribute failures to their phase (`NiaAdaptiveTest` = 6.1, `McpRelayTest` = 7.4); delta-only verification per owner rule; harness scenarios added for 6.1 (weak/fast host), 6.4 (killed link), 7.4 (dropped/reset relay connections).
- **Target Platform**: Android only (minSdk 29, targetSdk 36). `targetSdk` 37 work (`ACCESS_LOCAL_NETWORK`) is designed now, enforced at the 37 bump.
- **Project Type**: Android library modules + one app module + one new `:mcp` library module; the Cloudflare relay is a separate Worker + DO codebase (TypeScript, `wrangler`), documented in quickstart.md §2, not in the Android tree.
- **Performance Goals**: 6.1 controller evaluation is O(1) per window (no per-byte work); 6.4 probes are capped (one 1-byte ranged GET per link per run); the relay WS is one long-lived connection, not per-command; audit-log writes are fire-and-forget (never on the tool-call path's critical section).
- **Constraints**: NIA is deterministic + on-device learning only (no LLM, no cloud); "world's first most intelligent" never in user-facing copy; MCP default OFF + auto-off; permissions all default OFF; no Settings access via MCP; no E2E on the relay in v1.2; engine never depends on `:mcp` (FR-046); local LLM dropped, never spec.
- **Scale/Scope**: 16 user stories, ~118 FRs, 16 SCs, ~115 tasks; files touched — see Project Structure below.

## Constitution Check

| Principle | Check | Result |
|---|---|---|
| I. Bot contract is truth (here: docs + prior specs are truth) | Every FR traces to plan.md / architecture.md / flow doc / a prior spec; contradictions resolved in spec.md Clarifications with the governing source named | PASS |
| II. Research never guess | research.md verifies every "already exists" claim by reading code (file:line); NIA v2 figures are quoted with sources, never promised as NeoDM measurements | PASS |
| III. Zero visible defects | Settings UI (toggle, AI-access, pairing, audit log) follows the design tokens; Hallmark + UI/UX Pro Max gate applies at the UI tasks | PASS |
| IV. Performance hard requirement | Controller O(1)/window; probes capped; one WS; audit writes off the critical path; LOW-tier behaviour unchanged without measurement | PASS |
| V. Verify before delivery | Tests-first, one combined gate + one proof; no per-micro-phase gate (owner workflow) | PASS |
| VI. Truthful UI + role-safe surfaces | Suggestions are suggestions (never auto-applied); health verdicts are HEALTHY/DEAD/UNKNOWN/NOT_CHECKED (never a false DEAD); MCP tools refuse when OFF; audit log is the record | PASS |
| VII. SW never caches docs/API | N/A to this spec (no service-worker surface) | PASS |
| VIII. No mock data in the real product | Harness/fakes exist only in test sources; the real app uses real engine/repository data | PASS |
| IX. Ease first, tested before it ships | Every algorithm feature passes the ease test (spec.md FR-604/FR-605); no feature ships untested (combined gate) | PASS |
| X. Local-first | No GitHub push / CI until all phases 0–9 complete locally (owner rule) | PASS |

**Re-check after Phase 1 design**: two boundary judgments recorded as explicit decisions — (1) Phase 6 = 6.1–6.4 + toggle only (D6-1); the automation-design.md vision beyond that is already delivered in Phases 1–3 or deferred research, so this spec does not re-spec 2.12 or absorb NIA v2 sprints. (2) One MCP server, two transports (D7-1); the Rev 3 LAN remote and the flow-doc relay are not two servers, and no separate REST remote API is built.

## Project Structure

### Documentation (this feature)
```
specs/011-phase-6-7/
├── spec.md
├── plan.md
├── research.md
├── tasks.md
├── data-model.md
├── contracts/
│   └── phase-6-7.md
├── quickstart.md
├── checklists/
│   ├── requirements.md
│   └── phase-6-7.md
└── logs/
```

### Source Code (repository root)
```
core-engine/.../engine/
├── AdaptiveController.kt            NEW (6.1 live marginal-gain controller)
├── SegmentPlanner.kt                CHANGED (6.1: controller hook, per-run cap)
├── HostHistory.kt                   UNCHANGED (6.1 reads only)
└── DownloadEngine.kt               CHANGED (7.1: queue start/stop surface, if missing)
core-data/.../data/
├── NeoDMDatabase.kt                 CHANGED (v4: + hash_index, paired_devices, audit_log)
├── Migrations.kt                    CHANGED (MIGRATION_3_4)
├── HashIndexEntity.kt               NEW (6.3)
├── PairedDeviceEntity.kt            NEW (7.5)
├── AuditLogEntity.kt                NEW (7.8)
├── EngineSettings.kt                CHANGED (7 new keys)
└── schemas/.../4.json               NEW (generated, committed)
core-network/.../network/
├── HealthProbeClient.kt             NEW (6.4: GET Range 0-0 probe)
└── RelayWebSocketClient.kt          NEW (7.4: OkHttp newWebSocket client) — lives in :mcp, listed here for the transport seam
core-runtime/.../runtime/
└── (unchanged; CredentialRef, DeviceSignals, NetworkPolicy consumed as-is)
automation/.../
├── DownloadCommands.kt              NEW (7.1: the 7 commands)
├── CommandSchema.kt                 NEW (7.1: code-generated JSON Schemas)
└── AutomationModule.kt              CHANGED (placeholder comment fixed)
mcp/...                               NEW MODULE (7.2–7.9)
├── McpServer.kt                     NEW (Ktor CIO + MCP SDK, /mcp)
├── McpToolRegistry.kt               NEW (tool → command mapping + permission gate)
├── RelayClient.kt                   NEW (7.4: WSS client, reconnect/back-off)
├── PairingManager.kt                NEW (7.5: key gen, token lifecycle)
├── PermissionGate.kt                NEW (7.7: category checks)
├── AuditLogger.kt                   NEW (7.8: audit_log writer, redaction)
├── BrowserTools.kt                  NEW (7.6: 4 browser tools)
├── OAuthBridge.kt                   NEW (7.9: PKCE S256 + CIMD/DCR endpoints, separable)
├── LanTransport.kt                  NEW (7.2: private-LAN bind, trusted-network rule)
└── McpModule.kt                     NEW (DI module)
feature-browser/.../
└── (unchanged until Phase 4/5 lands BrowserEngine; 7.6 consumes it)
app/.../
├── ui/settings/NiaSettings.kt       NEW (6.0 toggle + 7.7 AI-access section)
├── ui/settings/MuseConnectScreen.kt NEW (7.5 pairing UI + connected state)
├── ui/settings/AuditLogScreen.kt    NEW (7.8 audit-log view + privacy note)
├── onboarding/NiaOffer.kt           NEW (6.0 first-run offer)
├── McpServiceHost.kt                NEW (7.3: app-open-only server host + auto-off)
└── AppModule.kt                     CHANGED (bind :mcp seams)
harness/.../scenarios/
├── NiaScenarios.kt                  NEW (6.1 weak/fast host; 6.4 killed link)
└── RelayScenarios.kt                NEW (7.4 dropped/reset relay connections)
relay/                                NEW (separate repo dir, TypeScript + wrangler)
├── worker/                          NEW (Worker entry, routing, rate limits, OAuth bridge)
└── do/                              NEW (one Durable Object per device, WSS holder)
```

**Structure Decision**: one new Android module (`:mcp`) + one new relay codebase. `:automation` stays the tool layer; `:mcp` is the MCP surface. The relay lives outside the Android tree because it is a Cloudflare Worker, not Android code — but its design, ownership, and deployment are part of this spec (quickstart.md §2).

## Implementation Phases (for the Tasks stage — dependency order)

### Phase A — Setup (shared infrastructure)
Harness inventory (what exists, what 6.1/6.4/7.4 need); MCP SDK spike (1 day, FR-722) + version pin; QR library licence check; relay account/hostname/deployment documented (FR-738); `EngineSettings` keys (toggle + permissions) defined.

### Phase B — Persisted state
v3→v4 migration (`hash_index`, `paired_devices`, `audit_log`); schema `4.json` generated + committed; `CredentialRef` token-ref plumbing for paired devices.

### Phase C — Phase 6 (NIA), release order inside the build
1. 6.0 toggle + onboarding offer (gates everything below).
2. 6.2 suggester + 6.3 duplicate check (v1.0 pair; both touch the add flow, so they land together).
3. 6.1 adaptive controller (v1.1; planner hook + harness A/B).
4. 6.4 health worker (v1.1; WorkManager periodic + probe client + list indicator).

### Phase D — Phase 7 (MCP), dependency order
1. 7.1 `DownloadCommands` + schemas (foundation for every tool).
2. 7.3 MCP server spike result → server + tool registry (LAN transport 7.2 lands with it — one server, one transport first).
3. 7.5 pairing + token lifecycle (needed by both transports).
4. 7.7 permissions + 7.8 audit log (the gate every tool passes through — before the relay goes live).
5. 7.4 relay (Worker + DO + WSS client) — after the permission gate exists.
6. 7.6 browser tools (gated on `BrowserEngine`; refuse cleanly until Phase 4/5 lands it).
7. 7.9 OAuth bridge (separable; may land after the Muse-only v1.2 cut).
8. 7.10 module + docs update (FR-002/FR-017, README, ArchitectureTest, stale comments, arch/plan doc updates).

### Phase E — Combined verification
One full gate + one proof for Phase 6–7 (tasks T110+). No per-micro-phase gates.

## Risks

| Risk | Impact | Mitigation |
|---|---|---|
| MCP SDK (pre-1.0) does not run on Android | 7.3 blocked | 1-day spike first (FR-722); hand-rolled JSON-RPC fallback recorded, not improvised |
| Phase 3/4/5 prerequisites slip (3.1, 3.2, 3.6, BrowserEngine, queues) | 6.2, 6.4, 7.5, 7.6, 7.1/7.2 slip with them | Spec gates each story on its prerequisite (FR-627, FR-755); stories refuse cleanly rather than half-build |
| Relay account/hostname undecided at build time | 7.4 cannot deploy | FR-738 forces documentation before the relay phase; local Worker + DO (wrangler dev) unblocks development |
| 6.1 controller fights the 2.6 learning rule | Limit oscillation, server bans | D6-2: read-only on `host_history`; learned limit is a ceiling; evidence rule wins any disagreement |
| 6.4 probes kill single-use links | User's links destroyed by the check | D6-4 conservative rule: never probe tokenised URLs unless the user opts in for that download |
| Prompt injection via filenames/URLs | AI tricked into destructive actions | FR-775/FR-777: explicit instruction + user-confirm; injected text is data, never an instruction |
| `specialUse` FGS deferred (app-open only) | Muse cannot reach the phone when the app is closed | Honest v1.2 scope (D7-7); auto-off timer + connected-state UI make the limit visible; follow-up named, not hidden |

## Complexity Tracking

Fill ONLY if Constitution Check has violations — there are none. Justified additions:
- One Room migration v3→v4 (three new tables; no existing-table changes).
- One new module `:mcp` (owner decision 2026-11-26; FR-002/FR-017 update required).
- One new codebase: the Cloudflare relay (Worker + DOs; the flow doc's build plan).
- Two new dependencies: Kotlin MCP SDK (pinned after spike) + Ktor CIO client (server already in catalog for the harness); QR library pending licence check.
- No other complexity added.
