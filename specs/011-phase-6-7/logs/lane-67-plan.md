# Phase 6–7 Implementation Plan — Lane 67 (PREP, read-only)

**Date**: 2026-11-28 (prep written ~07:40 PKT) | **Spec**: `specs/011-phase-6-7/` (spec 554 lines, plan, research, tasks T001–T100, data-model, contracts, quickstart)
**Status**: PREP ONLY. No production/test code written, no spec edits, no builds, no tests run. This plan is the handoff the implement lane(s) start from the moment the Phase 3+4 verification gate closes.
**Tree state at prep time** (all paths verified by reading code, 2026-11-28):
- Phase 3+4 implement DONE (all 5 lanes code-complete ~05:53 PKT); the combined Phase 3+4 verification gate is STILL RUNNING (fix round in progress; `specs/009-phase-3-ui/logs/gate-fixround-units.log` newest at prep time; no `proof.md` yet).
- tasks.md ticks at prep time: `specs/009` 82/112, `specs/010` 37/152. **Phase 5 (spec 010 T097–T152): 0/56 checked — not started.**
- Room is already at **v4** (see §1 — the spec's v3→v4 premise is stale).

## §0 — Read this first: the six divergences (spec vs tree)

These are the findings that change the implement lane's first moves. Everything else in the spec grounds cleanly.

| # | Divergence | What the spec assumes | What the tree actually has | Consequence |
|---|---|---|---|---|
| D-1 | **Schema version collision (BLOCKING for Foundational)** | Migration v3→v4, `MIGRATION_3_4`, schema `4.json`, DB version → 4 (data-model §1, tasks T012–T014) | DB is **already v4**: `NeoDMDatabase.kt:62-63` (11 entities incl. `PlaylistSegmentEntity`, `SiteRuleEntity`, `QueueEntity`, `CategoryEntity`, `DownloadMirrorEntity`, `DownloadTagEntity`, `DownloadsFtsEntity`), `Migrations.kt:86` already defines `MIGRATION_3_4` (Phase 3/4: `playlist_segments`, `site_rules`, `liveRecording` column, `queues`, `categories`, …), `DataModule.kt:73` registers `MIGRATION_1_2/2_3/3_4`, schemas `1.json`–`4.json` committed | **Rebase Foundational to v4→v5**: new `MIGRATION_4_5`, DB version → 5, schema `5.json`. T012–T014's text is stale and must be followed as v4→v5 (same three `CREATE TABLE`s, no existing-table change). The migration test (T014) must seed a **v4** DB (with Phase 3/4 rows present) and prove them untouched. Do NOT create a second `MIGRATION_3_4` or a second `4.json` — that would collide at compile/migration time. |
| D-2 | **`DownloadCommands` already exists (7.1 shrinks)** | T048 "Add `DownloadCommands`" — spec research (2026-11-27) says "No `DownloadCommands` exists anywhere" | `automation/.../DownloadCommands.kt` exists with the full 7-command interface (`list`, `add`, `pause`, `resume`, `remove`, `startQueue`, `stopQueue`, plus `observeBranch` + `probe`), `DefaultDownloadCommands` implemented, `DownloadCommandsModule.kt` + `DownloadCommandsTest.kt` (8 tests, happy-path/mechanics only). `startQueue`/`stopQueue` are implemented via queue promotion control, per contracts §8.2 — **no engine method by design** (KDoc lines 26–35) | T048 is ~80% done on arrival. Remaining 7.1 work: **T049** JSON Schemas (no `CommandSchema.kt` exists anywhere — verified by find), **T050** `AutomationGate` (no file exists), **T046** validation-failure + gate-OFF-refusal test legs (existing tests cover happy path only), **T047** UI-routing test. **T051 is NOT needed as written**: its own fallback branch applies — "if the Phase 3 queue API already provides them, wire to it instead of building a second one". No `DownloadEngine.startQueue/stopQueue` must be added; record that decision in the T051 log. `DownloadEngine.kt:14-66` still has no `list`/`remove`/`startQueue`/`stopQueue` — correct, leave it that way (FR-046 surface). |
| D-3 | **NIA toggle key + onboarding already exist (6.0 shrinks)** | T005/T015 define 7 new keys incl. `nia_enabled`; T020 adds the first-run offer | `niaEnabled` key EXISTS: `EngineSettings.kt:122` (interface) + `:378` (impl, default `false` via `NIA_ENABLED_KEY ?: false`). Onboarding offer EXISTS: `app/.../onboarding/OnboardingHost.kt:36,51,72` (reads the toggle, passes it to the screen) + `feature-downloads/.../ui/OnboardingScreen.kt:62,111` + strings `onboarding_nia` / `onboarding_nia_desc` in both `strings.xml`. `EngineTestFakes.kt:137-140` already carries the `niaEnabled` seam | T005/T015 shrink to **6 keys** (`mcp_enabled`, `mcp_auto_off_minutes`, `ai_perm_downloads`, `ai_perm_queue`, `ai_perm_browser`, `mcp_last_pairing_at`). T020 is largely done — verify the offer text has no superlative (grep at GO) rather than rebuilding it. **Still missing: T018** (the engine never reads `niaEnabled` — grep finds zero production reads outside the onboarding UI; the 6.0 gate is unwired) and **T019** (no `NiaSettings.kt`, no NIA section in `SettingsScreen.kt` — grep for "nia|intelligence" in `SettingsScreen.kt` returns nothing). |
| D-4 | **Browser tools have no engine method for link extraction (7.6 gap)** | T084 drives `BrowserEngine` for `browser_open` / `browser_navigate` / `browser_extract_links` / `browser_extract_media` | `BrowserEngine.kt:15-58` exists with `openTab`, `loadUrl` (= navigate), `setDownloadListener`, `cookiesFor`, `sniffedMedia(tabId)`, `suspendTab`/`closeTab`/`restoreTab`, `goBack`/`goForward`/`reload`, `findInPage`, `setDesktopMode`. **No `extractLinks` / `extractMedia` method exists anywhere** in `feature-browser` or `feature-extractor`. `sniffedMedia` covers media observed at intercept time (the 4.3 sniffer); page-hyperlink harvest (`<a href>`) has no engine path — it needs JS evaluation or DOM access, neither of which exists | T084 cannot be implemented as written without a prior decision at GO: either (a) add a link-harvest method to `BrowserEngine` (JS-evaluate, new engine work — scope it then), or (b) define `browser_extract_links` over the sniffer + download-capture data only and record the limitation honestly. Do NOT silently implement (a) inside T084 without naming it — it is new engine surface. `browser_extract_media` CAN ride on `sniffedMedia` + `DownloadCapture`. Also note: the engine has explicit tabs (`openTab` returns a tabId); 7.6's "single implicit tab" is a thin wrapper the `:mcp` layer must own, not an engine change. |
| D-5 | **Link-refresh path is unwired (6.4 refresh leg)** | FR-645: DEAD link offers refresh via `LinkRefresher` (4.4) | `CompositeLinkRefresher` exists (`app/.../CompositeLinkRefresher.kt:27`, nullable `browser`/`extractor` slots by design) and `AppModule.kt:162-163` binds `CompositeLinkRefresher(browser = null, extractor = null)`. The KDoc (`AppModule.kt:151-158`) says the browser slot stays null until BrowserBridge (4A T031) supplies the forwarded listener-event flow, and the extractor slot until Phase 5 T133. Until then a refresh returns null and the download stays FAILED with LINK_EXPIRED | 6.4's T040 "refresh offered" leg cannot pass end-to-end while both slots are null. At GO, re-check the binding: if still null, either the gate fixed the BrowserBridge wiring (verify), or T043 must scope the refresh offer to a fake/seam test and record the end-to-end leg as blocked on 4A-T031/Phase-5-T133. Do NOT invent a refresh implementor inside 6.4. |
| D-6 | **`allowBackup=false` already set (T074 no-op)** | T074 sets `android:allowBackup=false` in the manifest (FR-773); T069 asserts it | `app/src/main/AndroidManifest.xml:42-44`: `<application … android:allowBackup="false"` — already present | T074's manifest edit is a no-op; T069's assertion should pass immediately. Record it in the T074 log instead of re-editing the manifest. |

## §1 — Grounding: what exists vs what the spec assumes

Verified by reading the tree 2026-11-28. Line numbers are prep-time; re-verify at GO (the gate is editing files).

### Exists as the spec expects (no action beyond normal use)
- **Module set**: 10 modules in `settings.gradle.kts:17-27` (`:app`, `:core-runtime`, `:core-data`, `:core-network`, `:core-engine`, `:feature-downloads`, `:feature-browser`, `:feature-extractor`, `:feature-torrent`, `:automation`) + `:harness`, `:macrobenchmark`. **No `:mcp`** — T056 creates it. `ArchitectureTest.kt:165-175` (`engineNeverDependsOnBrowserExtractorTorrentMcpOrAutomation`, bans `..mcp..`) already anticipates it.
- **Module-set test**: `app/src/test/.../ModuleSetTest.kt` expects exactly the 10 FR-002 modules — T091 updates it to 11.
- **`host_history` (2.6)**: `HostHistoryEntity.kt:22-26` (`learnedConnectionLimit`, `avgThroughput`, `lastOutcome`); `HostHistory.kt:56-195` (`startingLimit`, `knownLimit`, `recordEvidence`, `recordCompletion`, `recordFailure`, `tierDefaultLimit`). Header comment says 6.1 reads it and adds no table — still true. 6.1 is read-only per D6-2.
- **`CredentialRef` / `CredentialStore`**: `core-runtime/.../CredentialRef.kt:32` (`InMemoryCredentialStore` test impl). **Production store EXISTS**: `core-data/.../KeystoreTinkCredentialStore.kt:46` (Keystore AES/GCM master key + Tink AEAD, DataStore blobs, alias-only) — T016's seam is live; T066 wires the token to it directly. Note the store lives in `:core-data`, not `:core-runtime` — `:mcp` will depend on `:core-data` for it (fine: core-data is a lower module; engine never touches it).
- **`downloads.sourceType` includes `MCP`**: `DownloadStatus.kt:55-61` — no schema change needed for MCP-tagged rows.
- **WorkManager 2.12.0 + scheduler patterns**: `SchedulerRunner.kt` (`app/.../execution/`), `SchedulerEngine.kt` + `SchedulerScreen.kt` (`feature-downloads/.../downloads/`) exist — 6.4's periodic worker reuses these patterns, does not invent new ones.
- **Harness**: `ScenarioRegistry.kt:36` `EXPECTED_COUNT = 28`, `FIRST_LIST` (28) + `extra` extension pattern (`Main.kt:133` `extraScenarios = listOf(...)`). `MediaScenarios` is a special-case handler in `ScenarioEngine.kt:57`, NOT a counted registry scenario. T038/T077 register via the `extra` pattern; `EXPECTED_COUNT` stays 28.
- **No `relay/` dir**; no `mcp` references in `app`/`core-*`/`automation` main sources (clean slate); Node v24.22.1 present on host (`/usr/bin/node`); **wrangler is NOT installed** — T078 installs it via npm at implement time (pin then).
- **No 6.x/7.x implementation files exist yet**: no `AdaptiveController`, `SuggestionEngine`, `DuplicateCheck`, `HealthProbeClient`, `NiaToggleTest`, `McpServer`, `PairingManager`, `AuditLog*` files anywhere outside `specs/`.

### Exists PARTIALLY (spec text needs the D-1…D-6 correction above)
- `DownloadCommands` (D-2), `nia_enabled` + onboarding (D-3), `BrowserEngine` without extraction (D-4), `CompositeLinkRefresher` with null slots (D-5), `allowBackup=false` (D-6).
- **Stale spec text to follow the tree, not the words**: data-model §1 ("version becomes 4") → 5; tasks.md Path Conventions "`:mcp` … (created in Phase 6)" → created in Phase 7 (T056); research.md "No `DownloadCommands` exists" / "No production Keystore+Tink store exists yet" / "No NIA toggle" — all superseded by the Phase 3 build; plan.md Project Structure lists `RelayWebSocketClient.kt` under `:core-network` while the text says it "lives in `:mcp`" — follow the text (it lives in `:mcp`); quickstart §1 lists `:mcp:…` in the compile command and then says omit it until the module exists — omit until T056.

### Does NOT exist yet (genuine new work)
- `:mcp` module; `McpServer`, `McpToolRegistry`, `RelayClient`, `PairingManager`, `PermissionGate`, `AuditLogger`, `BrowserTools`, `OAuthBridge`, `LanTransport`, `McpModule`, `McpServiceHost`.
- `AdaptiveController`, `SuggestionEngine`, `DuplicateCheck`, `HealthProbeClient`, `HealthCheckWorker`, `CommandSchema`, `AutomationGate`, `NiaSettings`, `MuseConnectScreen`, `AuditLogScreen`, `NiaOffer` (as a separate file — the onboarding offer exists inside `OnboardingHost`/`OnboardingScreen`; T020 decides whether a separate `NiaOffer.kt` is still wanted or the existing offer suffices — record the call).
- Room entities `HashIndexEntity`, `PairedDeviceEntity`, `AuditLogEntity` (+ DAOs); the 6 EngineSettings keys from D-3; `relay/` (TypeScript + wrangler).
- Settings UI surfaces: NIA toggle section (T019), AI-access section (T072), pairing screen (T065), audit-log screen (T074) — all new appends to the existing Settings navigation (`SettingsScreen.kt` exists in `feature-downloads`).

## §2 — Chunk order (100 tasks, tasks.md binding order)

Section order governs, not task-ID order. Compile checks only per chunk (owner workflow: full-phase build first, one verification gate after). Tests are written first per story and FAIL before implementation (compile-checked only, no execution until the combined gate).

### Chunk 0 — Setup (T001–T008) — FIRST, blocks nothing else but informs everything
| Task | What | Prerequisite / note |
|---|---|---|
| T001 | Harness inventory → `logs/harness-inventory.md` (28 scenarios + MediaScenarios special-case; new: 6.1 weak/fast host, 6.4 killed link, 7.4 dropped/reset relay) | Read-only; do first so T038/T077 register correctly |
| T002 | **MCP SDK spike (1 day, FR-722)** → `logs/mcp-sdk-spike.md`, pinned version + quarterly review | **Decision point for all of Phase 7**: if the spike fails, T056 builds the hand-rolled JSON-RPC fallback instead — record it, do not silently proceed. Spike first, before any `:mcp` code. Versions verified at prep: SDK **0.16.0** (see §4) |
| T003 | QR licence check → `logs/qr-license-check.md` | Pin: ZXing core **3.5.4**, Apache-2.0 (verified §4); verify from the resolved POM at implement time |
| T004 | Relay facts (FR-738) → quickstart §2 | **BLOCKED on the owner** (see §5). Until confirmed, mark each item OPEN; local `wrangler dev` unblocks development |
| T005 | 7 EngineSettings keys defined → `logs/settings-keys.md` | **6 keys, not 7** (D-3: `nia_enabled` exists). Record types/defaults/rules |
| T006 | 50+ messy-filename set → `logs/filename-test-set.md` | Parallel-safe; feeds T022 |
| T007 | Duplicate matrix → `logs/duplicate-matrix.md` | Parallel-safe; feeds T028/T029 |
| T008 | Health-probe budget → `logs/health-probe-budget.md` | Parallel-safe; feeds T041 |

### Chunk 1 — Foundational (T009–T016) — REBASED to v4→v5 (D-1)
| Task | What | Note |
|---|---|---|
| T009 | `HashIndexEntity` + DAO | New file, `core-data/.../data/` |
| T010 | `PairedDeviceEntity` + DAO | `tokenRef` = CredentialRef alias only, never the token |
| T011 | `AuditLogEntity` + DAO (`insertAndPrune`, 500-row ring, same pattern as `HealLogDao`) | New file |
| T012 | `MIGRATION_4_5` (was `MIGRATION_3_4` in the text) + register in `DataModule.kt:73` | Explicit-only: three `CREATE TABLE`, no `ALTER TABLE`, no data movement |
| T013 | Generate schema `5.json`, commit in the real tree immediately (rsync `--delete` wipes it from the sandbox copy) | Verify the JSON has the three new tables and no existing-table change |
| T014 | Migration test (seeded **v4** DB → v5, Phase 3/4 rows intact) | Seed must include Phase 3/4 tables (queues, categories, …) to prove them untouched |
| T015 | Implement the **6** new keys in `EngineSettings.kt` | `nia_enabled` already exists — do not re-add it |
| T016 | Token-ref plumbing via `CredentialStore` (+ test: no token value in Room/log/error) | Store exists (`KeystoreTinkCredentialStore`); this is the seam + assertion |

### Chunk 2 — 6.0 NIA toggle (T017–T021)
T017 `NiaToggleTest` (SC-6.0; OFF pins the Phase 2 fixed defaults) → T018 wire `nia_enabled` into `EngineImpl` (the gate read at download start; OFF = fixed-defaults path only) → T019 Settings toggle UI (new section; no superlative copy) → T020 onboarding offer (verify the existing offer; add `NiaOffer.kt` only if the existing `OnboardingHost`/`OnboardingScreen` offer is insufficient — record the call) → T021 compile gate → `logs/compile-6-0.md`.
**Gate to start**: Chunk 1 green (keys exist for the toggle to read).

### Chunk 3 — 6.2 + 6.3, v1.0 pair (T022–T033) — land together (both touch the add flow)
- **6.2** (T022–T027): T022 `SuggestionEngineTest` (reads the T006 set; bar ≥90%) + T023 add-dialog test → T024 pure `SuggestionEngine.kt` in `:core-engine` → T025 dialog integration (gated on 3.1 + 3.2 existing — they do; withhold, never guess, until then) → T026 one-line reason surfacing → T027 compile gate.
- **6.3** (T028–T033): T028 `DuplicateCheckTest` + T029 `DuplicateHarnessTest` → T030 `DuplicateCheck.kt` (cheap checks → partial hash after confirm; verdict enum) → T031 completion-time SHA-256 write in `EngineImpl` (same single pass as the 2.7 verify; prune on row delete) → T032 duplicate-warning UI (states the index covers only this app's downloads) → T033 compile gate.
- **Shared-file note**: `EngineImpl.kt` is touched by T031 and by Chunk 4 (T037 hook is in `SegmentPlanner`, not `EngineImpl`) — sequence T031 before any Chunk-4 engine edit, or coordinate explicitly.

### Chunk 4 — 6.1 + 6.4, v1.1 pair (T034–T045)
- **6.1** (T034–T039): T034 `NiaAdaptiveTest` (harness A/B weak/fast host; controller writes nothing to `host_history` — row diffed before/after) + T035 `AdaptiveControllerTest` (pure policy, injected `Clock`) → T036 pure `AdaptiveController.kt` in `:core-engine` (no I/O, no Room) → T037 planner hook in `SegmentPlanner.kt` (start at `host_history` starting count; apply decisions through the engine's per-run cap — `EngineImpl.kt:403` `queueMaxConcurrent` lambda is the existing seam pattern; 429 feeds both controller and the 2.4 evidence rule, evidence wins) → T038 `NiaScenarios.kt` (weak/fast host; also hosts the 6.4 killed-link scenario for T042; register via `Main.kt:133` `extra` pattern) → T039 compile gate.
  - **CAUTION**: `SegmentPlanner.kt` (`pickVictim` et al.) is a file the Phase 3+4 gate is actively fixing at prep time — re-read it at GO; do not assume its prep-time shape.
- **6.4** (T040–T045): T040 `NiaHealthTest` + T041 `HealthCheckWorkerTest` → T042 `HealthProbeClient.kt` in `:core-network` (`GET Range: bytes=0-0`, never HEAD) → T043 `HealthCheckWorker.kt` (WorkManager periodic, 15-min minimum, Wi-Fi-only; single-use exclusion per D6-4; verdicts HEALTHY/DEAD/UNKNOWN/NOT_CHECKED; refresh via `LinkRefresher`) → T044 list health indicator in the downloads UI → T045 compile gate.
  - **Dependency**: T043's refresh offer is blocked while the `CompositeLinkRefresher` slots are null (D-5) — see §3.

### Chunk 5 — 7.1 tool layer (T046–T052)
T046 `DownloadCommandsTest` (happy + **validation-failure + gate-OFF refusal** — the two legs the existing 8 tests lack) + T047 UI-routing test → T048 `DownloadCommands` (**mostly exists — D-2**: verify the 7 commands + add `observeBranch`/`probe` already there; fill only what's missing) → T049 `CommandSchema.kt` (code-generated JSON Schemas; validation before any engine call) → T050 `AutomationGate.kt` (same `mcp_enabled` master switch as the server, D7-13; OFF closes external routes, UI local calls always allowed) → T051 **no engine change** (D-2 fallback branch; record it) → T052 compile gate.
**Gate to start**: Chunk 1 green (no new dependency on Phase 6 stories — 7.1 is independent of NIA).

### Chunk 6 — 7.3 server + 7.2 LAN (T053–T061) — one server, one transport first
T053 `McpServerTest` + T054 `McpLanTest` (incl. FR-717 `ACCESS_LOCAL_NETWORK` fail-closed leg) + T055 client-compatibility guide test → T056 **create `:mcp`** (`mcp/build.gradle.kts`, `settings.gradle.kts` include, `McpModule.kt`; SDK pin from T002 + Ktor CIO — see §4; if the spike failed, hand-rolled JSON-RPC fallback) → T057 `McpServer.kt` (single `/mcp`, Streamable HTTP, default OFF, auto-off, app-open only, mDNS) → T058 `McpToolRegistry.kt` (every call passes the permission gate + audit log; never calls a command directly) → T059 `LanTransport.kt` (Ktor CIO HTTPS, private-LAN bind only, trusted-network rule, self-signed cert + SHA-256 fingerprint, `ACCESS_LOCAL_NETWORK` denied → fail closed) → T060 `mcp-clients.md` guide → T061 compile gate (now including `:mcp:…`).
**Note**: T058's registry calls T071's permission gate and T073's audit logger, which land in Chunk 7 — the registry must be written against their interfaces (define the seams in this chunk, implement the gate/audit in Chunk 7, wire in the Chunk 7 compile gate). Do not call commands directly as a shortcut.
**SDK API facts verified at prep** (see §4): the SDK's `mcpStreamableHttp` Ktor extension defaults to path `/mcp`, DNS-rebinding protection ON by default, session idle timeout 30 min — these map onto FR-724/FR-729 but are NOT the app's auto-off timer or Origin validation; both still need app code.

### Chunk 7 — 7.5 pairing + 7.7 permissions + 7.8 audit (T062–T075) — the gate every tool passes through, BEFORE the relay goes live
- **7.5** (T062–T067): T062 `PairingTest` + T063 pairing-UI test → T064 `PairingManager.kt` (128-bit base64url single-use key, 10-min expiry, per-device token lifecycle, revocation) → T065 `MuseConnectScreen.kt` (link + key + QR via T003's library; connected state + Disconnect) → T066 token storage via `CredentialStore` (the 3.6 store exists — wire it; never DataStore) → T067 compile gate.
- **7.7 + 7.8** (T068–T075): T068 `McpPermissionsTest` (matrix) + T069 `McpAuditTest` (incl. `allowBackup=false` manifest assertion — **already true, D-6**) + T070 pen-test checklist → T071 `PermissionGate.kt` (three DataStore toggles; check on every call, no revocation caching) → T072 AI-access Settings section (append to the existing Settings UI; all default OFF) → T073 `AuditLogger.kt` (redaction at write time, fire-and-forget, 500-row ring) → T074 `AuditLogScreen.kt` + privacy note + user-confirm wiring (manifest edit is a no-op — D-6) → T075 compile gate.
**Gate to start**: Chunk 6's `:mcp` module skeleton must exist (T056); the registry seams from Chunk 6 are the interface this chunk implements against.

### Chunk 8 — 7.4 relay + 7.6 browser tools (T076–T086)
- **7.4** (T076–T082): T076 `McpRelayTest` + T077 `RelayScenarios.kt` (dropped/reset/slow relay; `extra` pattern) → T078 relay in `relay/` (TypeScript + wrangler; echo → pairing → forwarding) → T079 `RelayClient.kt` (OkHttp `newWebSocket`, outbound only, reconnect + back-off, no command duplication) → T080 wire the relay transport into `McpServer.kt` (same registry as LAN — D7-1) → T081 `relay/README.md` (deployment from T004) → T082 compile gate (Android + `wrangler dev` echo smoke check).
  - **Hard gate**: T078/T081 cannot deploy without the FR-738 owner decision (§5). Development proceeds on local `wrangler dev` / Miniflare regardless.
- **7.6** (T083–T086): T083 `McpBrowserTest` (fake `BrowserEngine`) → T084 the 4 browser tools in `BrowserTools.kt` → T085 "browser not ready" refusal → T086 compile gate.
  - **Hard gap (D-4)**: `browser_extract_links` has no engine method. Resolve at GO (new `BrowserEngine` link-harvest method vs. sniffer-only scope) BEFORE T084 starts — do not discover it mid-chunk. `BrowserEngine` itself exists (Phase 4), so 7.6 does not wait on Phase 5.

### Chunk 9 — 7.9 OAuth bridge, separable (T087–T090)
T087 `OAuthBridgeTest` (+ relay-side tests) → T088 bridge in `relay/worker/` (PKCE S256 + CIMD/DCR, redirect, refresh, plan-tier enforcement) → T089 ChatGPT guide note in `mcp-clients.md` → T090 compile gate (Android unchanged + relay typecheck).
**Separable**: may land after the Muse-only v1.2 cut without disturbing earlier chunks. If time is short, this chunk is the one that slips — record it, do not silently cut it.

### Chunk 10 — 7.10 module + docs (T091–T096) — LAST among build chunks
T091 update `ModuleSetTest.kt` (11 modules) → T092 update FR-002/FR-017 in `specs/001-project-scaffolding/spec.md` → T093 fix the stale placeholder comments (`AutomationModule.kt` "WorkManager scheduler arrives in Phase 7 (Smart Automation)" — still present at prep time; `BrowserFeature.kt` "arrives in Phase 5") → T094 update `docs/architecture.md` §1.8/§9 + `docs/plan.md` §7.1–7.3 → T095 update the module README map → T096 compile gate.
**Why last**: the module-set test can only pass once `:mcp` fully exists.

### Chunk 11 — Combined-gate readiness (T097–T100) — docs only, no test execution
T097 quickstart completeness check (§1–§5 vs the built tree — incl. fixing the §1 `:mcp` wording and §2 relay facts) → T098 test-file inventory (`logs/test-inventory.md`) → T099 open on-device rows (`logs/open-on-device-rows.md`) → T100 cross-phase handoffs (`logs/handoffs.md`: Phase 9 arbiter, `specialUse` FGS follow-up, 3.6 store, NIA v2 homes, separable OAuth bridge).
Then: **ONE combined Phase 6–7 verification gate + one proof** (not a task here).

### Chunk dependency graph
```
Chunk 0 (Setup: T001–T008; T002 spike + T004 relay facts are decision points)
  → Chunk 1 (Foundational: T009–T016, v4→v5 rebase)
  → Chunk 2 (6.0: T017–T021)
  → Chunk 3 (6.2+6.3: T022–T033)
  → Chunk 4 (6.1+6.4: T034–T045)
  → Chunk 5 (7.1: T046–T052)            [independent of Chunks 2–4; needs Chunk 1 only]
  → Chunk 6 (7.3+7.2: T053–T061)        [needs T002 spike result + Chunk 5]
  → Chunk 7 (7.5+7.7+7.8: T062–T075)    [needs Chunk 6 module skeleton]
  → Chunk 8 (7.4+7.6: T076–T086)        [7.4 needs T004 owner decision to DEPLOY (dev on local wrangler regardless); 7.6 needs the D-4 decision]
  → Chunk 9 (7.9: T087–T090, separable) [needs Chunk 8 relay]
  → Chunk 10 (7.10: T091–T096)          [last]
  → Chunk 11 (Readiness: T097–T100) → ONE combined gate + proof
```
**Parallel-lane suggestion** (parent decides; sequencing is what matters, not the lane count):
- Lane 6: Chunks 0–4 (Phase 6; T002 spike belongs to Lane 7 but its RESULT gates Chunk 6 only — Phase 6 does not need it).
- Lane 7A: Chunks 5–6 (tool layer + server/LAN), starting once Chunk 1 is green (Chunk 5 needs only Chunk 1).
- Lane 7B: Chunk 7 (pairing/permissions/audit), starting once Chunk 6's module skeleton + registry seams exist.
- Lane 7C: Chunks 8–9 (relay + browser tools + OAuth), starting once Chunk 7's permission gate exists (7.4 must not go live before the gate).
- Chunk 10 + 11 are single-agent finish work after all lanes land.

## §3 — Dependencies on the Phase 3+4 gate AND on Phase 5

### What must be green before EACH chunk can start
| Chunk | Gate dependency (Phase 3+4) | Phase 5 dependency |
|---|---|---|
| 0 (Setup) | None — read-only inventory/spike/docs; can start while the gate runs | None |
| 1 (Foundational) | **Gate must be CLOSED.** The migration rebase (D-1) assumes the v4 schema the gate is verifying; a gate fix that changes v4 (entities, columns, `MIGRATION_3_4`) changes T012–T014. Do not start writing the migration while the gate is still editing `Migrations.kt` / `NeoDMDatabase.kt` | None |
| 2 (6.0) | Gate closed (engine + settings surface stable; `EngineImpl` is a gate-edited file) | None |
| 3 (6.2+6.3) | Gate closed (add dialog 3.1 + categories 3.2 + `EngineImpl` completion path are gate-edited files) | None for 6.2/6.3 as specced (title input is optional per D6-3; Phase 5's extractor could supply titles later — 6.2 must NOT depend on it) |
| 4 (6.1+6.4) | Gate closed (`SegmentPlanner.pickVictim` is a KNOWN gate failure at prep time — re-read at GO; `EngineImpl` + WorkManager hosts are gate-edited) | 6.4's refresh offer: blocked while `CompositeLinkRefresher` slots are null (D-5) — the browser slot is a Phase 4 item (BrowserBridge T031), the extractor slot is **Phase 5 T133**. If Phase 5 hasn't landed, scope T040's refresh leg to a fake/seam test and record the end-to-end leg as blocked |
| 5 (7.1) | Gate closed (`DownloadCommands` + `EngineModule` + `AppModule` are gate-edited files — the gate fixed the Dns/`@BindsOptionalOf` wiring in them) | None |
| 6 (7.3+7.2) | Gate closed (needs a stable tree; `:mcp` is new so it doesn't collide, but `AppModule` DI seams do) | None |
| 7 (7.5+7.7+7.8) | Gate closed | None (the 3.6 Keystore+Tink store EXISTS — T066 is unblocked) |
| 8 (7.4) | Gate closed | None for the relay itself; the relay's phone side is the `:mcp` server, not the extractor |
| 8 (7.6) | Gate closed | **No Phase 5 dependency for the tools as specced** (they drive `BrowserEngine`, Phase 4 — exists). The D-4 link-harvest gap is a `BrowserEngine` gap, not a Phase 5 gap. If the GO decision routes link extraction through the Phase 5 extractor instead, 7.6 then depends on Phase 5 landing first — record which route was chosen |
| 9 (7.9) | Gate closed | None (relay-side) |
| 10–11 | All chunks above landed | — |

### What to RE-VERIFY at GO (the moment the gate closes)
1. **v4 schema final form**: `NeoDMDatabase.kt` version + entity list, `Migrations.kt` `MIGRATION_3_4` contents, `4.json` identity hash — if the gate changed any of them, rebase Chunk 1 accordingly.
2. **Gate-edited files**: `SegmentPlanner.kt` (pickVictim), `EngineImpl.kt`, `EngineModule.kt` (Dns/`@BindsOptionalOf`), `AppModule.kt` (LinkRefresher binding — D-5), `ArchitectureTest.kt`, `DownloadCommands.kt` (any gate fix), `DiagnosticsTest.kt`. Read them fresh; do not trust prep-time line numbers.
3. **tasks.md ticks**: re-count 009 (82/112 at prep) and 010 (37/152 at prep) — the gate may tick more (e.g. lane A's T001–T024, T030/T032 appends, drag-reorder UI). Anything the gate changed in the 3.1/3.2/3.4/3.5/3.6 surfaces changes Chunks 2–4's assumptions.
4. **Phase 5 status**: confirm 0/56 vs started — if a Phase 5 lane has started, coordinate the `Extractor` interface (its methods are the 7.6-adjacent surface) and the T133 extractor slot in `CompositeLinkRefresher`.
5. **Harness scenario count**: `EXPECTED_COUNT` (28 at prep) + `Main.kt:133` extra wiring — the gate may have added scenarios.
6. **The 7 keys**: re-grep `EngineSettings.kt` for `mcp_*` / `ai_perm_*` — the gate must not have added any of them (it shouldn't have; if it did, T015 shrinks further).

### Phase 5 coordination (for the parent)
- Phase 5 = Extractor (spec 010 T097–T152, 56 tasks, 0/56 at prep). It is NOT a prerequisite for Phase 6–7 except: (a) the `CompositeLinkRefresher` extractor slot (T133) for 6.4's end-to-end refresh leg; (b) IF the GO decision routes `browser_extract_links` through the extractor (see D-4). Otherwise Phase 5 and Phase 6–7 can run in parallel lanes once the gate closes — but they share files (`AppModule.kt` DI, `CompositeLinkRefresher.kt`, `EngineModule.kt`, `feature-extractor/`). Agree file ownership before both lanes write: Phase 6–7 owns `AppModule`'s MCP bindings only by append; Phase 5 owns the extractor slot.
- The Phase 5 lane's `Extractor.extract(url, context)` interface already exists (`feature-extractor/.../Extractor.kt:13-22`, `FakeExtractor.kt`) — 6.2 must not depend on it for titles (D6-3).

## §4 — Versions / licences to pin at implement time (verified 2026-11-28)

All versions below were verified against Maven Central / the official SDK docs on 2026-11-28. Anything NOT in this table is unverified — verify it at the spike (T002) or the licence check (T003), never claim it.

| Dependency | Pin (implement time) | Licence | Verified source | Note |
|---|---|---|---|---|
| Kotlin MCP SDK (`io.modelcontextprotocol:kotlin-sdk-server`) | **0.16.0** (published 2026-10-27/28; previous 0.15.0 Jul 2026) | **MIT** (Anthropic) | Maven Central (`kotlin-sdk-server-jvm` 0.16.0; `kotlin-sdk-jvm`, `kotlin-sdk-client-jvm`, `kotlin-sdk-core-jvm` same version) + official docs at `kotlin.sdk.modelcontextprotocol.io` | Multiplatform SDK; Gradle resolves the JVM variant from the `kotlin-sdk-server` coordinate in an Android library module. **Pre-1.0 — quarterly review required (spec)**. The SDK does NOT bring a Ktor engine transitively — declare the engine separately (next row). The SDK's `mcpStreamableHttp` Ktor extension defaults to path `/mcp`, DNS-rebinding protection ON, session idle timeout 30 min — see Chunk 6 note. |
| Ktor CIO server (`io.ktor:ktor-server-cio`) | **3.6.0** (matches the catalog `ktor = 3.6.0`) | Apache-2.0 | Maven Central: 3.6.0 Sep 17 2026; 3.6.1 Oct 29 2026; **3.6.2 Nov 26 2026** (latest) | Pin 3.6.0 for catalog consistency (server-core/netty already 3.6.0). 3.6.1/3.6.2 exist if the spike needs a newer one — do NOT bump the whole catalog for the MCP module alone. `ktor-server-cio-jvm` 3.6.0's POM lists kotlin-stdlib 2.3.21 + coroutines 1.11.0 — compatible with the project's Kotlin 2.4.21 / coroutines 1.11.0. |
| ZXing core (`com.google.zxing:core`) | **3.5.4** (released Nov 11, 2025) | **Apache-2.0** | Maven Central: core 3.5.4 (145 usages); javase 3.5.4 same date | QR generation only needs `core` (`QRCodeWriter` → `BitMatrix` → `Bitmap` manually). Do NOT add `javase` (Java SE `BufferedImage` helpers — not for Android). T003 still verifies from the resolved POM at implement time, per the task. |
| Tink (`com.google.crypto.tink:tink-android`) | **1.24.0** (already in the catalog) | Apache-2.0 | `gradle/libs.versions.toml:65,172` | Already used by `KeystoreTinkCredentialStore` — no new pin. |
| WorkManager (`androidx.work:work-runtime`) | **2.12.0** (already in the catalog) | Apache-2.0 | `gradle/libs.versions.toml:187` (`work-runtime-ktx` is empty since 2.9.0 — use `work-runtime` only) | 6.4's periodic worker uses the existing artifact. |
| kotlinx-serialization-json | **1.9.0** (already in the catalog) | Apache-2.0 | `gradle/libs.versions.toml:222` | **Spike check (T002)**: MCP SDK 0.16.0's transitive serialization requirement must resolve against 1.9.0 — if the SDK needs a newer serialization, record it as a spike finding; do NOT silently bump the catalog (the journal snapshot depends on 1.9.0). A later Central listing shows kotlinx-serialization-json-jvm 1.12.0 exists — that is NOT a recommendation to upgrade. |
| OkHttp (relay WS client) | **5.4.0** (BOM, already in the catalog) | Apache-2.0 | Catalog | Zero new deps for the relay client (`newWebSocket`). |
| Room / Hilt / KSP / AGP | 2.8.5 / 2.60.1 / 2.3.12 / 9.5.3 (catalog, unchanged) | Apache-2.0 | Catalog | No change. |
| Wrangler (relay dev, not an app dep) | Install via npm at T078; pin the installed version in `relay/README.md` then | MIT (Cloudflare) — verify at install | Node v24.22.1 present on host; `wrangler` NOT installed at prep time | `wrangler dev` / Miniflare for local relay dev. Not part of the Android build. |

**Not verified / do not pin yet**: the exact MCP SDK Ktor-extension API surface for the pinned version (verify in the T002 spike against the 0.16.0 docs — the `mcpStreamableHttp` signature above is from the current official docs; confirm the `allowedHosts`/`allowedOrigins` parameters match the FR-729 Origin/Host requirement, and confirm whether the SDK validates `Origin` or only `Host`); the Cloudflare `wrangler` version (pin at install); any QR alternative if ZXing fails the licence check (record, don't substitute silently).

## §5 — OPEN: relay ownership (FR-738) — needs the owner before Phase 7.4 implement

**Status at prep: OPEN. Do NOT decide it in the implement lane.**
- What is undecided: whose Cloudflare account hosts the relay; the relay hostname/URL; the deployment procedure (who runs `wrangler deploy`, from where, with what credentials); cost/limits ownership.
- What is already verified (do not re-decide): Durable Objects are free on the Workers Free plan within limits (100k requests/day, hibernating idle DOs not billed, SQLite 5M rows read/day, 100k written/day, 5 GB stored; free-plan SQLite-backed DOs only; exceeding a free limit fails with an error, no surprise charges); paid starts $5/month. Relay = own Worker + DOs (one DO per device); no managed-realtime third party.
- What unblocks development without the decision: local Worker + DO via `wrangler dev` / Miniflare (echo → pairing → forwarding, contract §9.6). T078 proceeds on local dev regardless; T081 documents the real deployment once the owner confirms.
- **Action for the parent**: ask the owner for the FR-738 decision before Chunk 8 (7.4) starts — it is the only owner decision that gates a chunk. (The Play account type question is also still open since 2026-11-26, but it gates the Alpha/0.5 clock, not Phase 6–7.)

## §6 — Shared files (ownership + sequencing)

| File | Touched by | Rule |
|---|---|---|
| `core-data/.../Migrations.kt`, `NeoDMDatabase.kt`, `DataModule.kt` | Chunk 1 (T012) | Single writer (Chunk 1). The gate must be closed first (§3). Schema `5.json` copied to the real tree immediately after generation. |
| `core-data/.../EngineSettings.kt` | Chunk 1 (T015) | Append-only for the 6 new keys. Do NOT touch `niaEnabled` (exists). |
| `core-engine/.../EngineImpl.kt` | Chunk 2 (T018 gate read), Chunk 3 (T031 completion-time hash write) | Sequence T018 → T031; no other chunk writes it. The gate edits this file — re-read at GO. |
| `core-engine/.../SegmentPlanner.kt` | Chunk 4 (T037 hook) | Single writer. Re-read at GO (gate failure area). |
| `automation/.../DownloadCommands.kt` | Chunk 5 (T048 verification/fill) | Read-mostly; only fill what's missing. `AutomationModule.kt` stale comment fixed in Chunk 10 (T093), not here. |
| `app/.../AppModule.kt` | Chunk 5/6/7 (DI bindings for commands, `:mcp` seams, LinkRefresher) | Append-only; never rewrite. The gate fixed Dns wiring here — re-read at GO. |
| `app/.../MainActivity.kt` | Chunk 2/7 (nav destinations for NIA toggle, AI-access, pairing, audit screens) | Append-only destinations; the Phase 3 nav rebuild owns the structure. |
| `feature-downloads/.../ui/SettingsScreen.kt` | Chunk 2 (T019 NIA section), Chunk 7 (T072 AI-access section) | Two appends, one file — sequence T019 before T072, or one lane does both. |
| `harness/.../Main.kt:133` (`extraScenarios`) | Chunk 4 (T038), Chunk 8 (T077) | Append-only list; never touch `FIRST_LIST` or `EXPECTED_COUNT` (28). |
| `gradle/libs.versions.toml` | Chunk 0 (T002/T003 pins), Chunk 6 (T056) | Add `mcp-sdk = "0.16.0"`, `ktor-server-cio`, `zxing = "3.5.4"` version refs + library entries. Nothing else. |
| `settings.gradle.kts` | Chunk 6 (T056) | Add `include(":mcp")` once. |
| `specs/001-project-scaffolding/spec.md` | Chunk 10 (T092) | FR-002/FR-017 update only. |
| `docs/architecture.md`, `docs/plan.md`, README | Chunk 10 (T094/T095) | Docs only, last. |

**Coordination with the Phase 5 lane**: shared files are `AppModule.kt`, `CompositeLinkRefresher.kt`, `EngineModule.kt`, `feature-extractor/`. Phase 6–7 appends MCP bindings only; Phase 5 owns the extractor slot (T133) and the `Extractor` interface. If both lanes run in parallel, agree in advance that neither rewrites the other's sections — append-only, and re-read the file before each chunk's compile gate.

## §7 — Risks

| # | Risk | Impact | Mitigation / note |
|---|---|---|---|
| R1 | MCP SDK 0.16.0 (pre-1.0) does not run on Android (Ktor CIO engine, Hilt/Dagger KSP interaction, ProGuard/R8) | Chunk 6 blocked | T002 1-day spike FIRST; hand-rolled JSON-RPC over Ktor CIO fallback recorded in advance (not improvised). The spike must run the server on a real Android target (or at minimum the `:app` debug build), not just JVM. |
| R2 | SDK ↔ kotlinx-serialization version skew (catalog 1.9.0 vs SDK 0.16.0's requirement) | Resolution failure at T056 | Spike check (§4). If the SDK needs newer serialization, that is a catalog decision for the parent, not a silent bump — the journal snapshot depends on 1.9.0. |
| R3 | Schema rebase missed (someone implements v3→v4 literally) | Duplicate `MIGRATION_3_4` / duplicate `4.json` → compile or migration crash | D-1 is the first line of Chunk 1. The Chunk 1 compile gate must assert version = 5 and `5.json` exists. |
| R4 | `browser_extract_links` has no engine method (D-4) | T084 stalls mid-chunk | Decide at GO (new `BrowserEngine` method vs sniffer-only scope) before T084 starts. |
| R5 | 6.4 refresh leg unwired (D-5) | T040 end-to-end leg cannot pass | Scope to fake/seam test if slots are still null at GO; record as blocked on 4A-T031 / Phase-5-T133. |
| R6 | FR-738 relay ownership undecided when Chunk 8 starts | 7.4 can develop locally but cannot deploy | §5: ask the owner before Chunk 8. Local `wrangler dev` is not a substitute for the decision. |
| R7 | Gate fixes change v4 / gate-edited files after prep | Plan's grounding goes stale | §3 GO re-verification list — mandatory, not optional. |
| R8 | 6.1 controller fights the 2.6 learning rule (limit oscillation) | Server bans, worse downloads | D6-2 enforced by construction: read-only on `host_history`, learned limit is a ceiling, evidence wins any disagreement; T034 diffs the row before/after. |
| R9 | 6.4 probes kill single-use links | User's links destroyed by the check | D6-4 conservative rule is a contract §5.3 hard rule; T040 asserts never-probed for tokenised URLs. |
| R10 | Prompt injection via filenames/URLs | AI tricked into destructive actions | FR-775/FR-777: explicit instruction + user-confirm; injected text is data. T070 pen-test checklist covers it. |
| R11 | `specialUse` FGS deferred (app-open only) | Muse cannot reach the phone when the app is closed | Honest v1.2 scope (D7-7); auto-off + connected-state UI make the limit visible; follow-up named in T100, not hidden. |
| R12 | Cell OOM / sandbox contention (the Phase 3+4 build's dominant cost) | Compile gates die by daemon-stop/OOM, not code errors | Build serially per the owner workflow; use the isolated lane build scripts (`run-build-4b.sh` / `run-build-lanec.sh` pattern) if the shared script contends; launch compiles only into a quiet window (available ≥ 3.5 GB). Do NOT burn attempts into a busy cell. |
| R13 | `:mcp` module creation breaks the module-set test / ArchitectureTest | Chunk 10 fails late | T091/T092 are Chunk 10 for a reason — but run `ModuleSetTest` + `ArchitectureTest` at the Chunk 6 compile gate too, so a break is caught early, not at the end. |

## §8 — Open questions (not blockers except where marked)

1. **FR-738 relay ownership/hostname/deployment — BLOCKS Chunk 8 deployment** (§5). Owner decision needed before 7.4 implement.
2. **D-4 link-harvest route** — new `BrowserEngine` method vs sniffer-only scope. Decide at GO (implement-lane + parent call, not an owner question unless it changes the 7.6 surface).
3. **T020 `NiaOffer.kt`** — separate file or the existing `OnboardingHost`/`OnboardingScreen` offer suffices? Implement-lane call; record it.
4. **Play account type** — open since 2026-11-26; gates the Alpha/0.5 clock, not Phase 6–7. Do not block building on it.
5. **jlibtorrent pin** — Phase 9 gate decision (spec 012); unrelated to 6–7, listed only so it isn't confused with the MCP SDK pin.
6. **`mcp_last_pairing_at`** — informational DataStore key (nullable Long); confirm the DataStore impl pattern matches the existing nullable keys at T015 (there is no nullable-Long precedent in the 72-key file — check `lastChunkDownloadIds: Flow<String?>` as the nullable pattern).
7. **mDNS on Android 17 / `ACCESS_LOCAL_NETWORK`** — FR-717/FR-726 are designed now, enforced at the targetSdk 37 bump; v1.2 stays targetSdk 36. The T054 fail-closed leg must be written against the targetSdk-36 behaviour (permission does not exist yet — the test asserts the fail-closed path exists, not the permission itself). Confirm this reading at Chunk 6 start; if the spec means something else, record it.

## §9 — GO checklist (run the moment the Phase 3+4 gate closes)

- [ ] Gate proof exists (`specs/009-phase-3-ui/proof.md`); read its failures + decisions — any gate fix to `DownloadCommands`, `EngineImpl`, `SegmentPlanner`, `EngineModule`, `AppModule`, `ArchitectureTest` changes this plan's grounding.
- [ ] Re-run the §3 GO re-verification list (v4 final form, gate-edited files, task ticks, Phase 5 status, harness count, the 7 keys).
- [ ] Confirm the FR-738 owner decision status (asked? answered? still open → Chunk 8 proceeds on local `wrangler dev` only).
- [ ] Confirm the D-4 link-harvest decision.
- [ ] Confirm lane split (parent): Lane 6 / 7A / 7B / 7C as proposed in §2, or a single lane in chunk order.
- [ ] Confirm the cell is quiet before the first Chunk 1 compile (R12).

## Sources (prep-time verification)
- Spec 011: `spec.md` (554 lines, FR-600–FR-796, SC-6.0–SC-7.11), `plan.md`, `research.md`, `tasks.md` (T001–T100), `data-model.md`, `contracts/phase-6-7.md` (§1–§15), `quickstart.md` (§1–§5).
- Tree read 2026-11-28: `settings.gradle.kts:17-27`; `core-data/.../NeoDMDatabase.kt:62-63`, `Migrations.kt:86`, `DataModule.kt:73`, `EngineSettings.kt:122,378`, `KeystoreTinkCredentialStore.kt:46`, `HostHistoryEntity.kt:22-26`, `DownloadStatus.kt:55-61`; `core-engine/.../DownloadEngine.kt:14-66`, `HostHistory.kt:56-195`, `SegmentPlanner.kt:45-137`, `EngineImpl.kt:403,2171`; `core-runtime/.../CredentialRef.kt:32`; `automation/.../DownloadCommands.kt:20-146`, `AutomationModule.kt`, `DownloadCommandsTest.kt:52-144`; `feature-browser/.../BrowserEngine.kt:15-58`; `feature-extractor/.../Extractor.kt:13-22`; `app/.../AppModule.kt:151-163,186`, `CompositeLinkRefresher.kt:27`, `MainActivity.kt`, `AndroidManifest.xml:42-44`, `onboarding/OnboardingHost.kt:36-72`, `ArchitectureTest.kt:165-175`, `ModuleSetTest.kt:10-42`; `harness/.../ScenarioRegistry.kt:36`, `Main.kt:133`; `gradle/libs.versions.toml:14,65,172,187,199-201,222`.
- Versions verified 2026-11-28 from Maven Central / official SDK docs: MCP SDK 0.16.0 MIT (`io.modelcontextprotocol:kotlin-sdk-server-jvm`); Ktor CIO 3.6.0/3.6.1/3.6.2 Apache-2.0; ZXing core 3.5.4 Apache-2.0; SDK `mcpStreamableHttp` defaults (`/mcp`, DNS-rebinding ON, 30-min session idle timeout).
- Context (not re-verified by this lane): Phase 3+4 gate still running at prep time; Phase 5 0/56; 24h deadline ~19:57 PKT 2026-11-28; owner standing rules (delta testing, local-first, no GitHub/CI until all phases complete).
