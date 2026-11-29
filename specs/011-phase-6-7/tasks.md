# Phase 6–7 — Tasks

**Input**: `specs/011-phase-6-7/spec.md` (+ plan, research, data-model, contracts, quickstart)
**Prerequisites**: Phases 3, 4, 5 artefacts exist (3.1 add dialog + 3.2 categories for 6.2; 3.5 scheduler + 2.8 ladder for 6.4; 3.6 credential store for 7.5; 4/5 `BrowserEngine` for 7.6; 3.x queues for 7.1/7.2 queue commands). If a prerequisite slips, its dependent story slips with it — this spec does not re-build prerequisites.
**Tests**: tests-first — write the tests FIRST, ensure they FAIL before implementation (compile-checked only — no execution until the combined gate). Test names attribute failures to their phase (`NiaAdaptiveTest` = 6.1, `McpRelayTest` = 7.4, `NiaHealthTest` = 6.4, `McpLanTest` = 7.2, `McpServerTest` = 7.3, `McpBrowserTest` = 7.6, `McpPermissionsTest` = 7.7, `McpAuditTest` = 7.8).
**Organization**: tasks group per user story, in dependency order (not release order). The v1.0 pair (6.2 + 6.3) is built before the v1.1 pair (6.1 + 6.4); Phase 7 follows the plan.md Phase D order.
**Execution order rule (binding)**: section order governs, not task-ID order. A later phase must not start before the earlier phase's compile gate passes.
**Project rules (non-negotiable)**: no test execution during the build (compile checks only); no GitHub push / CI; no local LLM / cloud / model code; no "world's first most intelligent" in user-facing copy; no credential/token value in Room, logs, or error strings; engine never depends on `:mcp` (FR-046); BBR is a scheduler signal only, never pacing; 6.1 never writes `host_history`; delta-only verification.
**Carried-forward numbers (do not re-decide)**: NIA toggle default OFF; MCP default OFF; auto-off 30 min (range 5–480); pairing code 10 min, single-use, 8 digits; audit-log ring 500 rows; `hash_index` partial hash = SHA-256(first 64 KiB ‖ last 64 KiB); health probe `GET Range: bytes=0-0` (never HEAD), WorkManager minimum 15 min; starting connections 8 (unknown host); host-history ±1 rules and EWMA unchanged; "support nahi" error for magnet/.torrent before Phase 9.

## Format: [ID] [P?] [Story] Description

- `[P]` = parallel-safe (no shared file with another running task). At most one `[P]` task per shared file at a time.
- `[Story]` = the user story the task belongs to (e.g. `[US-6.1]`).
- Descriptions carry exact file paths + spec/contract/data-model § references. A task that touches a shared file names it; the next task on the same file is not `[P]`.

## Path Conventions

- `:core-engine` → `core-engine/src/main/java/com/dreamsofts/neodm/engine/`
- `:core-data` → `core-data/src/main/java/com/dreamsofts/neodm/data/`
- `:core-network` → `core-network/src/main/java/com/dreamsofts/neodm/network/`
- `:core-runtime` → `core-runtime/src/main/java/com/dreamsofts/neodm/runtime/`
- `:automation` → `automation/src/main/java/com/dreamsofts/neodm/automation/`
- `:mcp` → `mcp/src/main/java/com/dreamsofts/neodm/mcp/` (created in Phase 6)
- `:app` → `app/src/main/java/com/dreamsofts/neodm/`
- Tests → same module under `src/test/` (unit) or `src/test/.../engine/` (harness, `:core-engine`).

## Phase 1: Setup (Shared Infrastructure)

**Purpose**: everything every later phase needs — inventory, spike, licences, relay facts, test data.

- [x] T001 [US-6.0] Harness inventory: list the harness scenarios that exist today (registry count, names) and name the new ones this spec needs — 6.1 weak/fast host, 6.4 killed link, 7.4 dropped/reset relay connections — with the file each will live in (`harness/.../scenarios/NiaScenarios.kt`, `RelayScenarios.kt`); record in `logs/harness-inventory.md`.
- [ ] T002 [P] [US-7.3] MCP SDK spike (1 day, FR-722): prove the official Kotlin MCP SDK server runs on Android (Ktor CIO) in a throwaway module; record the pinned SDK version + quarterly review note in `logs/mcp-sdk-spike.md`; if it fails, record the hand-rolled JSON-RPC fallback as the decision (do not silently proceed).
- [x] T003 [P] [US-7.5] QR library licence check: verify the chosen QR-generation library's licence (Apache-2.0/MIT) from its resolved POM/source; record the pin + licence in `logs/qr-license-check.md`; if the pin fails, record the alternative (do not substitute silently).
- [x] T004 [US-7.4] Relay facts (FR-738): fill quickstart.md §2 — Cloudflare account owner, relay hostname/URL, deployment procedure, cost/limits. Until the owner confirms them, mark each OPEN in the file (do not invent a hostname).
- [x] T005 [US-6.0] EngineSettings keys defined: the 7 new keys from data-model.md §1.5 (`nia_enabled`, `mcp_enabled`, `mcp_auto_off_minutes`, `ai_perm_downloads`, `ai_perm_queue`, `ai_perm_browser`, `mcp_last_pairing_at`) with types, defaults, and rules, recorded in `logs/settings-keys.md` (implementation is T015).
- [x] T006 [P] [US-6.2] 50+ messy-filename set: collect 50+ real-world messy filenames (site spam suffixes, S01E02, year, version, Content-Disposition, bare-domain URLs) with an expected suggestion recorded per entry; save as `logs/filename-test-set.md` (the T022 test reads this file).
- [x] T007 [P] [US-6.3] Duplicate matrix defined: the test cases for SC-6.3 (same URL; same file different name; different file same size; range-unsupported server; running download) with expected verdicts; save as `logs/duplicate-matrix.md`.
- [x] T008 [P] [US-6.4] Health-probe budget defined: how probe sizes, battery, and data use are measured and recorded for SC-6.4 (probe count × 1-byte ranged GET + headers; WorkManager run cost); save as `logs/health-probe-budget.md`.

## Phase 2: Foundational (Persisted State)

**Purpose**: the v3→v4 migration and the three new tables, before any story builds on them.

- [x] T009 [P] [US-6.3] Add `HashIndexEntity` + `HashIndexDao` in `core-data/.../data/HashIndexEntity.kt` (data-model.md §1.1): `sha256` PK, `downloadId`, `sizeBytes`, `partialHash`; DAO `getBySha`, `getByPartial`, `upsert`, `prune`, `deleteBySha`.
- [x] T010 [P] [US-7.5] Add `PairedDeviceEntity` + `PairedDeviceDao` in `core-data/.../data/PairedDeviceEntity.kt` (data-model.md §1.2): `id` PK, `displayName`, `tokenRef` (CredentialRef alias only), `transport`, `createdAt`, `lastSeenAt`; DAO `get`, `getAll`, `upsert`, `delete`, `revokeAll`.
- [x] T011 [P] [US-7.8] Add `AuditLogEntity` + `AuditLogDao` in `core-data/.../data/AuditLogEntity.kt` (data-model.md §1.3): `id` autoGenerate, `ts`, `callerId`, `tool`, `argsRedacted`, `outcome`; DAO `insert`, `recent(limit)`, `insertAndPrune` (500-row ring, same pattern as `HealLogDao`).
- [x] T012 [US-6.3] Add `MIGRATION_3_4` in `core-data/.../data/Migrations.kt` (explicit-only: three `CREATE TABLE`, no `ALTER TABLE` on existing tables, no data movement) and register it; bump `NeoDMDatabase` version 3 → 4 in `core-data/.../data/NeoDMDatabase.kt` (entities + `hash_index`, `paired_devices`, `audit_log`).
- [x] T013 [US-6.3] Generate schema `4.json` (`core-data/schemas/com.dreamsofts.neodm.data.NeoDMDatabase/4.json`) and commit it in the real tree immediately (rsync `--delete` wipes generated files from the sandbox copy — copy it back at once); verify the JSON contains the three new tables and no existing-table change.
- [x] T014 [US-6.3] Add migration test in `core-data/src/test/.../data/MigrationTest.kt`: a seeded v3 database (downloads/segments/heal_log/host_history rows) migrates to v4 with all rows intact, the three new tables present and empty, no other table touched (contract §6, data-model.md §1).
- [x] T015 [US-6.0] Implement the 7 `EngineSettings` keys from T005 in `core-data/.../data/EngineSettings.kt` (interface + `DataStoreEngineSettings`): `nia_enabled` (default false), `mcp_enabled` (default false), `mcp_auto_off_minutes` (default 30, clamp 5–480), `ai_perm_downloads`/`ai_perm_queue`/`ai_perm_browser` (default false), `mcp_last_pairing_at` (nullable).
- [x] T016 [US-7.5] Token-ref plumbing: `PairedDeviceEntity.tokenRef` resolves/stores via `CredentialStore` (`core-runtime/.../runtime/CredentialRef.kt`); add the `resolve`/`store` seam the 3.6 production store will plug into; assert in a test that no token value is ever written to Room, a log, or an error string (contract §10.2).

## Phase 3: US-6.0 — NIA master toggle

**Purpose**: the gate every Phase 6 story sits behind. **Goal**: NIA OFF by default; OFF behaviour byte-identical to Phase 2 fixed defaults.
**Independent Test**: with the toggle OFF, a download's connection count, checkpoint cadence, and retry behaviour match the Phase 2 fixed defaults; with it ON, the 6.1 controller engages (US-6.1 test).

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only — no execution until the combined gate)**

### Tests for User Story 6.0
- [x] T017 [US-6.0] Add `NiaToggleTest.kt` in `core-engine/src/test/.../engine/` (SC-6.0): toggle OFF → download starts at exactly 8 connections and never changes count; toggle ON → controller engages; toggle OFF mid-download → falls back to fixed defaults without failing; missing `nia_enabled` key reads as OFF; onboarding strings contain no superlative claim (grep-backed assertion).

### Implementation for User Story 6.0
- [x] T018 [US-6.0] Wire `nia_enabled` into the engine in `core-engine/.../engine/EngineImpl.kt` (spec FR-601/FR-602, contract §1.2): the NIA gate read at download start; OFF = fixed-defaults path only; ON = adaptive paths allowed. No adaptive code path may run when OFF.
- [x] T019 [US-6.0] Add the Settings toggle in `app/.../ui/settings/NiaSettings.kt` (spec FR-600/FR-606): label "Neo Intelligence Algorithm (NIA)", professional English, takes effect without restart; add the strings to `app/src/main/res/values/strings.xml` (no superlative wording — gate greps for it, quickstart.md §4).
- [x] T020 [US-6.0] Add the first-run onboarding offer in `app/.../onboarding/NiaOffer.kt` (spec FR-603): one explanatory line, toggle offered, no "world's most intelligent" wording.

### 6.0 Compile gate
- [x] T021 [US-6.0] Run quickstart.md §1 (main + test sources + assembleDebug); record BUILD SUCCESSFUL in `logs/compile-6-0.md`. **Checkpoint**: toggle exists, OFF is the default, OFF behaviour is pinned by test.

## Phase 4: US-6.2 + US-6.3 (v1.0 pair — add-flow stories)

**Purpose**: the two v1.0 NIA stories, both touching the add flow, landed together.

### US-6.2 — Smart file name / folder suggestion
**Goal**: the add dialog suggests a clean name + folder; nothing auto-applies. **Independent Test**: the 50+ messy-filename set (T006) — recorded pass rate, bar ≥90% exact-or-acceptable, 0 auto-applies, 0 crashes.

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only — no execution until the combined gate)**

#### Tests for User Story 6.2
- [x] T022 [US-6.2] Add `SuggestionEngineTest.kt` in `core-engine/src/test/.../engine/` (SC-6.2): reads `logs/filename-test-set.md` entries — spam-suffix strip, S01E02/year/version preserved, Content-Disposition → URL → title order, title never invented, MIME/extension/domain → category/folder; suggestion-only (no auto-apply path exists).
- [x] T023 [P] [US-6.2] Add the add-dialog suggestion test in `app/src/test/.../`: suggestion shown in the dialog; user edit wins; confirm-without-edit uses the suggestion; no-category-yet → suggestion withheld (FR-627).

#### Implementation for User Story 6.2
- [x] T024 [US-6.2] Add the pure suggestion engine in `core-engine/.../engine/SuggestionEngine.kt` (spec FR-621–FR-624, contract §3): pure function of (URL, Content-Disposition, page title?, MIME, extension, domain) → `Suggestion { suggestedName, suggestedFolder, suggestedCategory, reason }`; no I/O, no model, no network beyond the probe.
- [x] T025 [US-6.2] Integrate the suggestion into the add dialog (Phase 3.1) in `app/.../ui/` (spec FR-625): show suggestion + reason, editable, confirm uses it, edit wins; gated on 3.1 + 3.2 existing (withhold, never guess, until they exist).
- [x] T026 [US-6.2] Add the one-line reason surfacing (spec FR-605, contract §1.5): every suggestion shows its reason ("removed site suffix", "episode pattern kept", …).

#### 6.2 Compile gate
- [x] T027 [US-6.2] Run quickstart.md §1; record BUILD SUCCESSFUL in `logs/compile-6-2.md`. **Checkpoint**: suggester pure + tested, dialog shows it, nothing auto-applies.

### US-6.3 — Duplicate warning
**Goal**: adding a file he already has warns him first. **Independent Test**: the duplicate matrix (T007) — same file different name warns; different file same size does not warn; same URL warns before network; range-unsupported falls back to size+name only.

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only — no execution until the combined gate)**

#### Tests for User Story 6.3
- [x] T028 [US-6.3] Add `DuplicateCheckTest.kt` in `core-engine/src/test/.../engine/` (SC-6.3): the T007 matrix as unit tests against `HashIndexDao` + the duplicate-check use case (fake DAO + fake ranged fetch).
- [x] T029 [P] [US-6.3] Add `DuplicateHarnessTest.kt` in `core-engine/src/test/.../engine/` (SC-6.3): real-harness legs — same file different name → warning with original date; different file same size → no warning; range-unsupported server → size+name warning only, no ranged request attempted.

#### Implementation for User Story 6.3
- [x] T030 [US-6.3] Add the duplicate-check use case in `core-engine/.../engine/DuplicateCheck.kt` (spec FR-632–FR-635, contract §4): cheap checks (URL, name+size) → post-confirm partial hash (two ranged requests, first + last 64 KiB) → verdict enum (`NO_MATCH` | `SAME_URL` | `SAME_NAME_SIZE` | `PARTIAL_HASH_MATCH` | `EXACT_MATCH`); a warning never blocks.
- [x] T031 [US-6.3] Wire completion-time SHA-256 detection in `core-engine/.../engine/EngineImpl.kt` (spec FR-636, contract §4.5): write the `hash_index` row in the same single pass as the 2.7 verify (no extra read); prune the row when the download row is deleted.
- [x] T032 [US-6.3] Add the duplicate-warning UI in the add flow in `app/.../ui/` (spec FR-637): warning shows the original date and states the index covers only this app's downloads (G-23).

#### 6.3 Compile gate
- [x] T033 [US-6.3] Run quickstart.md §1; record BUILD SUCCESSFUL in `logs/compile-6-3.md`. **Checkpoint**: `hash_index` written at completion, read at add, matrix green (tests written, not run).

## Phase 5: US-6.1 + US-6.4 (v1.1 pair)

### US-6.1 — Adaptive segment count
**Goal**: connections adapt to the host while downloading. **Independent Test**: harness A/B — adaptive vs fixed-32 on a weak host (adaptive wins: fewer errors) and on a fast host (equal-or-better); `host_history` written only by 2.6 rules.

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only — no execution until the combined gate)**

#### Tests for User Story 6.1
- [x] T034 [US-6.1] Add `NiaAdaptiveTest.kt` in `core-engine/src/test/.../engine/` (SC-6.1): harness A/B legs (weak host + fast host, adaptive vs fixed-32); flat-curve → no add; 429 → count drops + back-off; controller writes nothing to `host_history` (row diffed before/after); learned limit is a ceiling (controller never exceeds it); throughput alone never lowers the limit.
- [x] T035 [P] [US-6.1] Add `AdaptiveControllerTest.kt` in `core-engine/src/test/.../engine/` (SC-6.1): pure-policy unit tests — windowed average (one noisy sample never triggers), two flat windows block adding, 429 back-off timing, floor of 1 connection, injected `Clock` (no real time).

#### Implementation for User Story 6.1
- [x] T036 [US-6.1] Add the pure controller in `core-engine/.../engine/AdaptiveController.kt` (spec FR-611–FR-617, contract §2): `currentConnections`, `windowThroughput`, `flatWindows`, `backoffUntilMs`, `lastDecisionReason`; measurements in, count decision + reason out; no I/O, no Room, injected `Clock`.
- [x] T037 [US-6.1] Hook the controller into the planner in `core-engine/.../engine/SegmentPlanner.kt` (spec FR-612–FR-614): start at the `host_history` starting count, apply the controller's live decisions through the engine's per-run cap (never by editing the row); 429 feeds both the controller and the 2.4 evidence rule (evidence wins any disagreement).
- [x] T038 [US-6.1] Add the 6.1 harness scenarios in `harness/.../scenarios/NiaScenarios.kt` (weak host + fast host for the A/B legs); register them and bump the registry count; the scenario file also hosts the 6.4 killed-link scenario (T042).

#### 6.1 Compile gate
- [x] T039 [US-6.1] Run quickstart.md §1; record BUILD SUCCESSFUL in `logs/compile-6-1.md`. **Checkpoint**: controller pure + tested, planner hooked, `host_history` untouched by 6.1.

### US-6.4 — Dead-link health check
**Goal**: a dead link warns him before the download fails. **Independent Test**: harness kills a link; the next health-check run flags it DEAD with refresh offered; single-use URL never probed; probe budget recorded.

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only — no execution until the combined gate)**

#### Tests for User Story 6.4
- [x] T040 [US-6.4] Add `NiaHealthTest.kt` in `core-engine/src/test/.../engine/` (SC-6.4): harness killed-link leg (flagged DEAD + refresh offered); single-use URL (`expires=`/`signature=`) never probed; mobile-data-only defers (Wi-Fi-only default); never opted in → no probe runs; unreachable host → UNKNOWN, never false DEAD; probe is `GET Range: bytes=0-0`, never HEAD (request-log assertion).
- [x] T041 [P] [US-6.4] Add `HealthCheckWorkerTest.kt` in `core-engine/src/test/.../engine/` (SC-6.4): WorkManager periodic constraints (15-min minimum, Doze-deferrable, Wi-Fi-only), verdict mapping, budget recording per T008.

#### Implementation for User Story 6.4
- [x] T042 [US-6.4] Add the probe client in `core-network/.../network/HealthProbeClient.kt` (spec FR-642, contract §5.2): `GET Range: bytes=0-0` only; returns status + validators; never HEAD; never follows a probe into a download.
- [x] T043 [US-6.4] Add the health worker in `core-engine/.../engine/HealthCheckWorker.kt` (spec FR-641–FR-646, contract §5): WorkManager periodic work; per-link verdict (HEALTHY/DEAD/UNKNOWN/NOT_CHECKED); single-use exclusion per D6-4; expiry-pattern score warns only; refresh path via `LinkRefresher` (4.4); list health indicator surfaced to the UI.
- [x] T044 [US-6.4] Add the list health indicator in the downloads UI in `app/.../ui/` (spec FR-647): per-link indicator + DEAD warning with refresh action; "not checked — single-use link" state for excluded URLs.

#### 6.4 Compile gate
- [x] T045 [US-6.4] Run quickstart.md §1; record BUILD SUCCESSFUL in `logs/compile-6-4.md`. **Checkpoint**: worker periodic + Wi-Fi-only, probe is ranged GET, single-use never probed.

## Phase 6: US-7.1 — Internal tool layer

**Purpose**: the foundation every Phase 7 tool stands on. **Goal**: all 7 commands through one layer; UI writes route through it.
**Independent Test**: each command unit-tested (happy + validation + gate-OFF refusal); UI write-actions verified to route through `DownloadCommands`.

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only — no execution until the combined gate)**

### Tests for User Story 7.1
- [x] T046 [US-7.1] Add `DownloadCommandsTest.kt` in `automation/src/test/.../` (SC-7.1): all 7 commands — happy path, schema-validation failure (malformed URL, bad args), gate-OFF refusal (external route closed, UI local call allowed); `remove` keeps files by default, deletes only on explicit instruction after pause; magnet/`.torrent` → "support nahi" error.
- [x] T047 [P] [US-7.1] Add the UI-routing test in `app/src/test/.../` (SC-7.1): UI write-actions (add/pause/resume/remove/queue) call `DownloadCommands`; reads come from repositories (code-inspection test + fake-command assertion).

### Implementation for User Story 7.1
- [x] T048 [US-7.1] Add `DownloadCommands` in `automation/.../DownloadCommands.kt` (spec FR-701–FR-707, contract §6): `list`, `add`, `pause`, `resume`, `remove`, `startQueue`, `stopQueue` over `DownloadEngine` + repositories; field names match Mister's 7 MCP tools for interop, descriptions rewritten in our own words.
- [x] T049 [US-7.1] Add code-generated JSON Schemas in `automation/.../CommandSchema.kt` (spec FR-702, contract §6.2): one schema per command, generated from the command definitions; validation runs before any engine call.
- [x] T050 [US-7.1] Add the automation gate in `automation/.../AutomationGate.kt` (spec FR-704, D7-13): OFF by default; closes every external route when OFF; UI local calls always allowed. The gate is the same `mcp_enabled` master switch as the server (D7-13); record the mapping in the file's KDoc.
- [x] T051 [US-7.1] Add the queue start/stop engine surface in `core-engine/.../engine/DownloadEngine.kt` (spec FR-701): `startQueue`/`stopQueue` (no such methods exist today — queues are Phase 3; if the Phase 3 queue API already provides them, wire to it instead of building a second one and record which in the task log).

### 7.1 Compile gate
- [x] T052 [US-7.1] Run quickstart.md §1; record BUILD SUCCESSFUL in `logs/compile-7-1.md`. **Checkpoint**: 7 commands exist, schemas validate, gate closes external routes.

## Phase 7: US-7.3 + US-7.2 — MCP server + LAN transport (one server, one transport first)

**Purpose**: the MCP server with its LAN transport, before the relay or pairing lands. **Goal**: all 7 tools callable from MCP Inspector + Claude Code over LAN.
**Independent Test**: the 7 tools each called from MCP Inspector + Claude Code against the LAN endpoint; server-off → refused; Origin/Host tests pass; on-device two-phone/LAN test passes.

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only — no execution until the combined gate)**

### Tests for User Stories 7.3 + 7.2
- [x] T053 [US-7.3] Add `McpServerTest.kt` in `mcp/src/test/.../` (SC-7.3): `/mcp` endpoint serves Streamable HTTP; each of the 7 tools returns a typed result; server OFF → connection refused; forged Origin/Host rejected; auto-off after `mcp_auto_off_minutes`; screen-off turns it off; mDNS advertisement is present; TLS two modes verified (HTTPS + CA guide path, LAN-only HTTP + token with warning).
- [x] T054 [P] [US-7.2] Add `McpLanTest.kt` in `mcp/src/test/.../` (SC-7.2): LAN transport binds private addresses only (public address never binds); trusted-network rule (public/cafe Wi-Fi → no bind or open warning); unpaired device sees no list; remote capabilities are exactly the 7 tools + total speed + free disk (no settings, no paths); `ACCESS_LOCAL_NETWORK` denied → inbound LAN fails closed with a clear in-app explanation (FR-717).
- [x] T055 [P] [US-7.3] Add the client-compatibility guide test in `mcp/src/test/.../` (SC-7.3): the guide file exists and states Claude.ai/Desktop custom connectors cannot reach the LAN server and documents the `mcp-remote` stdio bridge (content assertion, not a live client test).

### Implementation for User Stories 7.3 + 7.2
- [x] T056 [US-7.3] Create the `:mcp` module (`mcp/build.gradle.kts`, `settings.gradle.kts` include, `mcp/src/main/.../McpModule.kt`) with the pinned MCP SDK version from T002 + Ktor CIO (spec FR-721/FR-722, contract §8.1–§8.2); if the T002 spike failed, build the hand-rolled JSON-RPC fallback instead and record it.
- [x] T057 [US-7.3] Add the MCP server in `mcp/.../McpServer.kt` (spec FR-723–FR-729, contract §8): single endpoint `/mcp`, Streamable HTTP, 7 tools through the tool registry; default OFF; auto-off timer; app-open only (no `specialUse` FGS); mDNS advertisement.
- [x] T058 [US-7.3] Add the tool registry in `mcp/.../McpToolRegistry.kt` (spec FR-723, contract §8.3): tool name → `DownloadCommands` call; every call passes the permission gate (T071) and is audit-logged (T073) — the registry never calls a command directly.
- [x] T059 [US-7.2] Add the LAN transport in `mcp/.../LanTransport.kt` (spec FR-711–FR-717, contract §7): Ktor CIO HTTPS server, private-LAN bind only, trusted-network rule, self-signed cert + SHA-256 fingerprint, `ACCESS_LOCAL_NETWORK` denied → fail closed with a clear explanation.
- [x] T060 [US-7.3] Add the client-compatibility guide in `mcp/src/main/assets/mcp-clients.md` (spec FR-728): Claude Code (`--transport http`), Cursor, MCP Inspector verified; Claude.ai/Desktop cannot connect (cloud connectors, private IP unreachable); `mcp-remote` stdio bridge documented; TLS two-mode guide (HTTPS + CA / `NODE_EXTRA_CA_CERTS`, or opt-in LAN-only HTTP + token with warning).

### 7.3 + 7.2 Compile gate
- [x] T061 [US-7.3] Run quickstart.md §1 (now including `:mcp:…`); record BUILD SUCCESSFUL in `logs/compile-7-3.md`. **Checkpoint**: `:mcp` exists, server serves `/mcp` over LAN, guide written.

## Phase 8: US-7.5 + US-7.7 + US-7.8 — Pairing, permissions, audit (the gate every tool passes through)

**Purpose**: pairing + the permission gate + the audit log, before the relay goes live. **Goal**: one pairing scheme, categories enforced on the phone, every AI action logged.

### US-7.5 — Pairing + "Connect to Muse" UI
**Independent Test**: pairing round-trip (generate → pair → connected → disconnect → old token rejected); key reuse rejected; token never in logs/Room plain text.

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only — no execution until the combined gate)**

#### Tests for User Story 7.5
- [x] T062 [US-7.5] Add `PairingTest.kt` in `mcp/src/test/.../` (SC-7.5): key is single-use (reuse rejected), expires after 10 min (expiry does not revoke a paired token), token stored encrypted (never in Room/log/error plain text — grep-backed assertion), disconnect revokes at once, re-pairing invalidates the old token, clearing app data drops the token.
- [x] T063 [P] [US-7.5] Add the pairing-UI test in `app/src/test/.../` (SC-7.5): "Connect to Muse" shows link + key + QR; connected state shows client name + Disconnect; disconnect revokes.

#### Implementation for User Story 7.5
- [x] T064 [US-7.5] Add `PairingManager` in `mcp/.../PairingManager.kt` (spec FR-741–FR-747, contract §10): 128-bit base64url single-use key, 10-min expiry, per-device token lifecycle, revocation (row delete + `CredentialRef` delete), re-pairing invalidates the old token.
- [x] T065 [US-7.5] Add the "Connect to Muse" screen in `app/.../ui/settings/MuseConnectScreen.kt` (spec FR-741/FR-743): link + key as text and QR (library from T003), connected state + Disconnect button, last-pairing time shown.
- [x] T066 [US-7.5] Wire token storage to `CredentialStore` in `mcp/.../PairingManager.kt` (spec FR-742, contract §10.2): token via the 3.6 Keystore+Tink store (T016 seam); if 3.6 has not landed, the interface seam holds and the task records the blocker (never store the token in DataStore).

#### 7.5 Compile gate
- [x] T067 [US-7.5] Run quickstart.md §1; record BUILD SUCCESSFUL in `logs/compile-7-5.md`. **Checkpoint**: pairing round-trips, token encrypted, disconnect revokes.

### US-7.7 + US-7.8 — Permissions + audit log
**Independent Test**: permission matrix (each category OFF refuses, ON allows; MCP setting-change refused; mid-session OFF stops tools at once) + audit-log tests (every call logged, args redacted, 500-row ring).

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only — no execution until the combined gate)**

#### Tests for User Stories 7.7 + 7.8
- [x] T068 [US-7.7] Add `McpPermissionsTest.kt` in `mcp/src/test/.../` (SC-7.7): the permission matrix — Downloads/Queue/Browser each OFF → its tools refused (with reason, audit-logged), each ON → allowed; an MCP call that reads/changes a setting → refused; category flipped OFF mid-session → next call refused; all categories OFF + server ON → every tool still refuses.
- [x] T069 [P] [US-7.8] Add `McpAuditTest.kt` in `mcp/src/test/.../` (SC-7.8): every AI action (success + refusal) writes one row with tool/redacted args/outcome/timestamp; credential-bearing args never appear in a row; >500 actions prune to 500 (ring); audit-write failure never breaks the tool call; `android:allowBackup=false` is set in the app manifest (FR-773 — manifest assertion).
- [x] T070 [P] [US-7.8] Add the penetration-style negative test list in `logs/pen-test-checklist.md` (SC-7.8): wrong token, reused code, gate OFF, category OFF, server OFF, forged Origin/Host, settings-access attempt — each with the expected refusal; the manual run happens in the combined gate, not here.

#### Implementation for User Stories 7.7 + 7.8
- [x] T071 [US-7.7] Add the permission gate in `mcp/.../PermissionGate.kt` (spec FR-761–FR-767, contract §12): three DataStore toggles (T015 keys), check runs on the phone on every tool call (no caching of revocation), refusal carries a permission reason and is audit-logged.
- [x] T072 [US-7.7] Add the AI-access Settings section in `app/.../ui/settings/NiaSettings.kt` (spec FR-761): Downloads / Queue / Browser toggles, all default OFF, professional English; only the user in-app can change them (no MCP path exists to them — assert by test T068).
- [x] T073 [US-7.8] Add the audit logger in `mcp/.../AuditLogger.kt` (spec FR-771/FR-772/FR-776, contract §13): redaction at write time, fire-and-forget write (never breaks the call), 500-row ring via `AuditLogDao.insertAndPrune`.
- [x] T074 [US-7.8] Add the audit-log screen + privacy note in `app/.../ui/settings/AuditLogScreen.kt` (spec FR-771/FR-774): newest-first list, write-failure counter, privacy note stating file names and addresses go to the AI service; destructive-tool user-confirm offered per FR-775 (wired to the `remove` command path); set `android:allowBackup=false` in `app/src/main/AndroidManifest.xml` (FR-773 — no token hashes / Room in cloud backup).

#### 7.7 + 7.8 Compile gate
- [x] T075 [US-7.7] Run quickstart.md §1; record BUILD SUCCESSFUL in `logs/compile-7-7.md`. **Checkpoint**: permission matrix enforced on the phone, audit log records everything.

## Phase 9: US-7.4 + US-7.6 — Relay + browser tools

### US-7.4 — Cloudflare relay (Muse-connect)
**Goal**: Muse in chat drives the phone through the relay. **Independent Test**: local relay (Worker + DO, echo first) + MCP Inspector end-to-end over the relay; harness dropped/reset-connection scenarios pass; relay-down fails clearly.

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only — no execution until the combined gate)**

#### Tests for User Story 7.4
- [x] T076 [US-7.4] Add `McpRelayTest.kt` in `mcp/src/test/.../` (SC-7.4): outbound WSS only (no inbound ports — assertion on the client), one DO per device (relay routing test against the local Worker + DO), Muse command round-trip (pause via the relay), relay-down → clear relay error + disconnected state, WSS drop → reconnect with back-off and no duplicated commands.
- [x] T077 [P] [US-7.4] Add the relay harness scenarios in `harness/.../scenarios/RelayScenarios.kt` (SC-7.4): dropped connection mid-command, reset connection, slow relay; register them and bump the registry count.

#### Implementation for User Story 7.4
- [x] T078 [US-7.4] Build the relay in `relay/` (TypeScript + wrangler) in order echo → pairing → forwarding (spec FR-736, contract §9.6): Worker entry (routing, rate limits, Origin/Host validation), one Durable Object per device (live WSS holder), no download content stored (commands + results only).
- [x] T079 [US-7.4] Add the relay WS client in `mcp/.../RelayClient.kt` (spec FR-732–FR-735, contract §9): OkHttp `newWebSocket` (zero new deps), outbound only, reconnect with back-off, no command duplication, clear relay error on downtime, disconnected state surfaced to the UI.
- [x] T080 [US-7.4] Wire the relay transport into the MCP server in `mcp/.../McpServer.kt` (spec FR-733): the same tool registry serves the relay transport as the LAN transport (one server, two transports — Decision 7-1); the relay never overrides the phone's permission check (FR-767).
- [x] T081 [US-7.4] Document the relay deployment from T004 in `relay/README.md` (spec FR-738): account owner, hostname/URL, deploy steps, cost/limits, what happens when the relay is down (user-facing wording).

#### 7.4 Compile gate
- [x] T082 [US-7.4] Run quickstart.md §1 (Android) + `wrangler dev` smoke check for the relay (echo responds); record both in `logs/compile-7-4.md`. **Checkpoint**: Muse command round-trips through Worker → DO → phone WSS.

### US-7.6 — Browser tools
**Goal**: Muse opens pages and extracts download links. **Independent Test**: open → navigate → extract links/media → `add_download` from an extracted link; permission OFF refused; page-text read refused.

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only — no execution until the combined gate)**

#### Tests for User Story 7.6
- [x] T083 [US-7.6] Add `McpBrowserTest.kt` in `mcp/src/test/.../` (SC-7.6): against a fake `BrowserEngine` — open → navigate → extract links/media → `add_download` with `SourceType.MCP`; Browser permission OFF → refused; page-text read / form / click attempt → refused; no `BrowserEngine` → "browser not ready" error; empty page → empty list, not an error.

#### Implementation for User Story 7.6
- [x] T084 [US-7.6] Add the 4 browser tools in `mcp/.../BrowserTools.kt` (spec FR-751–FR-757, contract §11): `browser_open`, `browser_navigate`, `browser_extract_links`, `browser_extract_media` driving `BrowserEngine`; results map to `add_download` (`SourceType.MCP`); lazy browser start; single implicit tab.
- [x] T085 [US-7.6] Add the "browser not ready" refusal (spec FR-755): when the Phase 4/5 `BrowserEngine` does not exist, every browser tool refuses with the clear error — never starts a half-built engine. (If `BrowserEngine` exists by build time, wire to it instead and record which.)

#### 7.6 Compile gate
- [x] T086 [US-7.6] Run quickstart.md §1; record BUILD SUCCESSFUL in `logs/compile-7-6.md`. **Checkpoint**: 4 browser tools exist, links map to `add_download`, out-of-scope calls refuse.

## Phase 10: US-7.9 + US-7.10 — OAuth bridge (separable) + module/docs update

### US-7.9 — ChatGPT OAuth bridge (separable)
**Goal**: ChatGPT connects through the same relay with OAuth. **Independent Test**: OAuth flow (PKCE + DCR + redirect + refresh); tier-gating (Plus/Pro write refused, Business write allowed).

> **NOTE: Write these tests FIRST, ensure they FAIL before implementation (compile-checked only — no execution until the combined gate)**

#### Tests for User Story 7.9
- [x] T087 [US-7.9] Add `OAuthBridgeTest.kt` in `mcp/src/test/.../` + relay-side tests in `relay/` (SC-7.9): PKCE S256 + CIMD/DCR completes, redirect is exactly `chatgpt.com/connector_platform_oauth_redirect`, refresh token issued (`offline_access`); Plus/Pro write → refused; Business/Enterprise/Edu write → allowed; bridge changes no tool/pairing/permission behaviour (regression assertions).

#### Implementation for User Story 7.9
- [x] T088 [US-7.9] Add the OAuth bridge in `relay/worker/` (spec FR-781–FR-786, contract §14): PKCE S256 + CIMD/DCR endpoints, redirect handling, refresh-token issuance, plan-tier enforcement on the relay (Plus/Pro read/fetch-only); no phone-side OAuth client code (the relay is the authorization server).
- [x] T089 [US-7.9] Add the ChatGPT guide note in `mcp/src/main/assets/mcp-clients.md` (spec FR-784): custom MCP is web-only (not mobile apps); plan-tier table (Plus/Pro read-only, Business+ write).

#### 7.9 Compile gate
- [x] T090 [US-7.9] Run quickstart.md §1 (Android, unchanged) + relay typecheck (`wrangler dev` smoke); record both in `logs/compile-7-9.md`. **Checkpoint**: bridge completes OAuth, tiers enforced, Muse-only path untouched.

### US-7.10 — Module + docs update
**Goal**: `:mcp` exists and the docs say so. **Independent Test**: module-set test passes with 11 modules; `ArchitectureTest` passes; no stale placeholder comments remain.

#### Tests for User Story 7.10
- [x] T091 [US-7.10] Update the module-set test in `app/src/test/.../ModuleSetTest.kt` (SC-7.10): the set is 11 modules (`:mcp` added); README module map matches; `ArchitectureTest.engineNeverDependsOnBrowserExtractorTorrentMcpOrAutomation` still passes (FR-046).

#### Implementation for User Story 7.10
- [x] T092 [US-7.10] Update FR-002/FR-017 in `specs/001-project-scaffolding/spec.md` (spec FR-791): module set 10 → 11, `:mcp` listed with its owned surface; the FR-017 "CI fails if a module is added without updating" rule is satisfied by this task (README + architecture test updated in the same change).
- [x] T093 [US-7.10] Fix the stale placeholder comments in `automation/.../AutomationModule.kt` and `feature-browser/.../BrowserFeature.kt` (spec FR-793): correct the Phase 7 / Phase 5 arrival claims to the actual plan.
- [x] T094 [US-7.10] Update the docs in `docs/architecture.md` §1.8/§9 and `docs/plan.md` §7.1–7.3 (spec FR-794): the `:mcp` split and one-server-two-transports design replace the old `:automation`-owns-MCP text; the in-app-assistant "model decision open" wording is corrected to parked/dropped.
- [x] T095 [US-7.10] Update the module README map (spec FR-795): `:mcp` listed with its owned surface (MCP server, relay WS client, pairing, tool registry, permission checks, audit log, LAN transport).

#### 7.10 Compile gate
- [x] T096 [US-7.10] Run quickstart.md §1; record BUILD SUCCESSFUL in `logs/compile-7-10.md`. **Checkpoint**: 11 modules, docs match the build, no stale comments.

## Phase 11: Combined-gate readiness

**Purpose**: the gate can run without hunting for missing pieces. No test execution here.

- [ ] T097 [US-7.11] Quickstart completeness check (SC-7.11): verify quickstart.md §1–§5 against the built tree (module list incl. `:mcp`, relay section filled from T004/T081, harness ports, env vars, test-name → phase mapping); fix what is wrong or stale in the quickstart itself.
- [ ] T098 [US-7.11] Test-file inventory (`logs/test-inventory.md`, SC-7.11): every test file written across Phases 1–10 with its story, SCs, harness env (unit / fake / real / fake+real), and `@Test` counts (annotation counts, not executed results — nothing has run).
- [ ] T099 [US-7.11] Open on-device rows record (`logs/open-on-device-rows.md`, SC-7.11): every on-device row left OPEN across 6.0–7.10 (two-phone LAN, real Muse-through-relay on mobile data, public-Wi-Fi trusted-network, real weak-host A/B, Doze/battery, 1 GiB benchmark, true kill/reboot) — what is open, which device/Android version it needs, why a phone is required; owner rule recorded (owner tests on his device after the full plan).
- [ ] T100 [US-7.11] Cross-phase handoffs record (`logs/handoffs.md`, SC-7.11): consolidate the handoffs this spec creates — Phase 9 arbiter (still the single global bucket; `:mcp` never acquires from `SpeedLimiter` directly), Phase 8 `specialUse` FGS follow-up (Play declaration + demo video), Phase 3.6 credential store (7.5 consumes it; if it slipped, T066 records the blocker), NIA v2 research (deferred items and their homes), ChatGPT OAuth bridge if it ships after v1.2 (Muse-only first). Nothing invented.

## Dependencies & Execution Order

```
Setup (T001–T008) → Foundational (T009–T016, migration + tables + keys)
  → 6.0 toggle (T017–T021)
  → 6.2 + 6.3 (T022–T033, v1.0 pair)
  → 6.1 + 6.4 (T034–T045, v1.1 pair)
  → 7.1 tool layer (T046–T052)
  → 7.3 server + 7.2 LAN (T053–T061)
  → 7.5 pairing (T062–T067) → 7.7 + 7.8 permissions + audit (T068–T075)
  → 7.4 relay (T076–T082) → 7.6 browser tools (T083–T086)
  → 7.9 OAuth bridge (T087–T090, separable) → 7.10 module + docs (T091–T096)
  → Readiness (T097–T100) → ONE combined verification gate + proof (not a task here)
```

**Order notes**: the 7.7/7.8 permission gate lands before the 7.4 relay goes live (no tool may reach the network before the gate exists); the 7.6 browser tools land after the relay because they are the lowest-priority tool surface and depend on the Phase 4/5 engine; 7.9 is separable and may land after the Muse-only v1.2 cut without disturbing any earlier phase; 7.10 is last among the build phases because the module-set test can only pass once `:mcp` fully exists.

## Task counts

| Micro-phase / story | Tasks | Stories |
|---|---|---|
| Setup (Phase 1) | 8 | — |
| Foundational (Phase 2) | 8 | — |
| 6.0 NIA toggle | 5 | US-6.0 |
| 6.2 Suggestion | 6 | US-6.2 |
| 6.3 Duplicates | 6 | US-6.3 |
| 6.1 Adaptive | 6 | US-6.1 |
| 6.4 Health check | 6 | US-6.4 |
| 7.1 Tool layer | 7 | US-7.1 |
| 7.3 + 7.2 Server + LAN | 9 | US-7.3, US-7.2 |
| 7.5 Pairing | 6 | US-7.5 |
| 7.7 + 7.8 Permissions + audit | 8 | US-7.7, US-7.8 |
| 7.4 Relay | 7 | US-7.4 |
| 7.6 Browser tools | 4 | US-7.6 |
| 7.9 OAuth bridge | 4 | US-7.9 |
| 7.10 Module + docs | 6 | US-7.10 |
| Readiness (Phase 11) | 4 | US-7.11 |
| **Total** | **100** | **16** |

T001–T100, no gaps. All unchecked at spec time (the combined gate checks them off only when their verification passes).

## Coverage — every FR has a task, every SC has a test task

### FR → tasks

| FR | Tasks |
|---|---|
| FR-600–FR-607 (6.0) | T005, T015, T017–T021 |
| FR-611–FR-619 (6.1) | T034–T039 |
| FR-621–FR-628 (6.2) | T006, T022–T027 |
| FR-631–FR-638 (6.3) | T007, T009, T012–T014, T028–T033 |
| FR-641–FR-649 (6.4) | T008, T040–T045 |
| FR-701–FR-708 (7.1) | T046–T052 |
| FR-711–FR-718 (7.2) | T054, T059, T061, T062–T067 (FR-713/FR-714 pairing) |
| FR-721–FR-729 (7.3) | T002, T053, T055–T058, T060–T061 |
| FR-731–FR-739 (7.4) | T004, T076–T082 |
| FR-741–FR-748 (7.5) | T003, T010, T016, T062–T067 |
| FR-751–FR-757 (7.6) | T083–T086 |
| FR-761–FR-768 (7.7) | T015, T068, T071–T072, T075 |
| FR-771–FR-779 (7.8) | T011, T069–T070, T073–T075 |
| FR-781–FR-786 (7.9) | T087–T090 |
| FR-791–FR-796 (7.10) | T091–T096 |
| Scope FRs (…607, …619, …628, …638, …649, …708, …718, …729, …739, …748, …757, …768, …779, …786, …796) | Covered by their story's compile gate + checklists + quickstart §4 |

### SC → test tasks

| SC | Test tasks |
|---|---|
| SC-6.0 | T017 |
| SC-6.1 | T034, T035 |
| SC-6.2 | T022, T023 |
| SC-6.3 | T028, T029 |
| SC-6.4 | T040, T041 |
| SC-7.1 | T046, T047 |
| SC-7.2 | T054 |
| SC-7.3 | T053, T055 |
| SC-7.4 | T076, T077 |
| SC-7.5 | T062, T063 |
| SC-7.6 | T083 |
| SC-7.7 | T068 |
| SC-7.8 | T069, T070 |
| SC-7.9 | T087 |
| SC-7.10 | T091 |
| SC-7.11 | T097–T100 (readiness; the gate itself is the test) |

### Analyze history

- Round 1 (self-analyze, 2026-11-27, this spec): mechanical check — T001–T100 no gaps, no dupes; 120 new FRs; 16 SCs; 16 stories; task-count table sums to 100. Coverage + contradiction check found 5 gaps, all repaired in-file before delivery — (1) FR-717 (`ACCESS_LOCAL_NETWORK`) had an implementation task (T059) but no test leg: added to T054; (2) FR-726 (mDNS) + FR-727 (TLS two modes) had implementation (T057/T060) but no test legs: added to T053; (3) FR-773 `allowBackup=false` had no task at all: added the manifest assertion to T069 and the manifest change to T074; (4) FR-713/FR-714 (pairing, in the 7.2 block) were mapped only to 7.2 tasks: the FR→tasks table now also maps them to the 7.5 pairing tasks T062–T067; (5) undocumented decision — the 7.1 automation gate vs the 7.3 MCP server switch: recorded as D7-13 (one master switch, `mcp_enabled`) in spec.md + contract §6.4; T050 already assumed it. Contradiction check: the spec.md "UI calls are local and always allowed" (Edge Cases §7.1) vs contract §6.4 — reconciled (the gate closes external routes, never the app's own UI; both texts now say so, plus D7-13). Missing-handoff check: FR-017 satisfaction is present as T092 (not added during analyze — it was in the first draft); the cross-phase handoffs record (T100) covers the Phase 9 arbiter, the `specialUse` follow-up, the 3.6 store, NIA v2 homes, and the separable OAuth bridge. Analyze passes with 0 open issues.
