# Chunk 5 — 7.1 tool layer (T046–T052) — implement log

Date: 2026-11-29 (01:xx PKT start-gate check → compile gate below).
Lane: 7A. Scope: spec 011 Chunks 5–6, Chunk 5 here (T046–T052).

## Start gate — SATISFIED 2026-11-28 21:09 UTC (02:09 PKT)

Verified from disk before any implementation write:

- `MIGRATION_4_5` present (`Migrations.kt:238`).
- DB version 5 (`NeoDMDatabase.kt:63`).
- `core-data/schemas/.../5.json`: version 5, 14 entities incl.
  `hash_index`, `paired_devices`, `audit_log`; identityHash
  `aa57c105b886ca62a271a8e0041570b3`.
- All 6 keys landed (interface `EngineSettings.kt:131-162`, impl
  `:425-461`): `mcp_enabled` false, `mcp_auto_off_minutes` 30
  (clamped 5–480), `ai_perm_downloads/queue/browser` false,
  `mcp_last_pairing_at` null.
- Lane 6 Chunk 1 compile: `logs/chunk1-main.log`,
  **BUILD SUCCESSFUL in 23m 26s** (115 actionable tasks: 89 executed,
  26 from cache) — incl. `:app:kspDebugKotlin` +
  `:app:compileDebugKotlin`.
- Lane 7A gate-poll script stopped after the gate cleared (no
  polling process remains).

## T046 — DownloadCommandsTest legs (done, tests first)

`automation/.../DownloadCommandsTest.kt`, 8 new tests (16 total):

1. `schema is generated from the DTO with url the only required add field`
   — pins descriptor generation: `type: object`,
   `additionalProperties: false`, `required == ["url"]`, `queueId`
   integer, `ids` array-of-integer.
2. `schema rejects a malformed URL and a bad checksum`.
3. `schema rejects magnet and torrent with support nahi` — both throw
   `CommandValidationException` with message exactly `"support nahi"`.
4. `schema accepts a valid add and maps it to the engine request` —
   all 9 fields mapped, `sourceType == MCP`.
5. `schema rejects empty ids and an unknown list status` (+ a valid
   status filter passes).
6. `gate OFF refuses every command and the engine sees nothing` —
   all 9 methods throw `AutomationGateClosedException`; the fake
   engine records zero calls and the repo stays empty.
7. `gate ON delegates every command`.

## T047 — UI-routing test (done)

New file `app/src/test/java/com/dreamsofts/neodm/UiRoutingTest.kt`
(2 tests, Robolectric, `UnconfinedTestDispatcher` main — the
DownloadsListTest precedent):

1. `uiWriteActionFilesImportDownloadCommands` — positive complement
   to `ArchitectureTest.uiFilesNeverImportEngineOrRoomWritePaths`:
   the 6 UI write-action files (MainActivity, QuickAccessActions,
   DownloadTileService, QueueViewModel, AddDownloadViewModel,
   DownloadsListViewModel) all import
   `com.dreamsofts.neodm.automation.DownloadCommands`.
2. `listBulkActionsReachTheFakeCommands` — `DownloadsListViewModel`
   with a recording fake: `pauseAll()` pauses only the RUNNING row,
   `startAll()` resumes only the PAUSED row, `removeAll()` removes
   both. Rows come from the fake commands' `observeBranch`, never Room.

## T048 — verify-only: the 7 commands exist (done, no code change)

`automation/.../DownloadCommands.kt:42-87` — `list`, `add`, `pause`,
`resume`, `remove`, `startQueue`, `stopQueue` all present on the
`DownloadCommands` interface, implemented by
`DefaultDownloadCommands` (`:97-146`) and provided by
`DownloadCommandsModule` (`:app` Hilt graph). `startQueue`/`stopQueue`
work via queue promotion (`getPromotionSnapshot` + engine
resume/pause) — no engine-surface work was needed. Nothing rebuilt.

## T049 — CommandSchema (done)

New file `automation/.../CommandSchema.kt` (12,218 bytes):

- `McpTool` enum (7 tool names) + 7 `@Serializable` arg DTOs.
- Field names match Mister's 7 tools (source:
  `docs/architecture.md:281` — add: URL, start-now/queue, folder,
  file name, category, checksum, Referer, User-Agent, Cookie; list:
  id/status/substring/category/queue filters; remove keeps files
  unless told otherwise). Snake-case throughout.
- **Deliberate exclusion — no `cookie` arg**: a raw cookie value may
  never be stored on a row (G-15); cookies arrive only as an opaque
  `cookieRef` via the browser handoff (Phase 4.2). A `cookie` key is
  rejected as an unknown key. Carries to T060 (`mcp-clients.md` note).
- Schemas are **generated from the DTOs' serial descriptors**
  (`schemaFor`): `type: object`, one property per field,
  `required` = fields without a default, `additionalProperties:
  false`, `ids` as array-of-integer. A schema change without a code
  change is impossible by construction.
- `validate(tool, JsonObject)`: strict decode
  (`ignoreUnknownKeys = false` — unknown keys / missing required /
  wrong JSON types rejected) + semantic checks. Magnet/`.torrent`
  checked FIRST → `"support nahi"` (FR-706) before the generic URL
  rule; URL via `DownloadValidation.isValidUrl` (shared with the UI
  add sheet + engine); checksum via `isValidExpectedHash`; fileName
  separator rule; `ids` non-empty; list `status` must be a
  `DownloadStatus` name.
- `toEnqueueRequest` maps the DTO to `EnqueueRequest`
  (`sourceType = MCP`, contracts §11.2) and re-validates first, so a
  caller that skips `validate` still cannot enqueue a magnet link.
- Dependency: `kotlinx-serialization-json` 1.9.0 + the
  `kotlin-serialization` plugin in `automation/build.gradle.kts`
  (core-runtime journal precedent). **Note for Chunk 6:** the T002
  spike proved the MCP SDK lifts the resolved serialization version
  to 1.11.0 project-wide; the descriptor API used here
  (`elementsCount` / `getElementDescriptor` / `isOptional` / `kind`)
  is stable across 1.9.0 → 1.11.0, and journal compat is proven at
  the T056/T061 gate, not assumed.

## T050 — AutomationGate (done)

New file `automation/.../AutomationGate.kt` (3,351 bytes):

- `AutomationGate(mcpEnabled: Flow<Boolean>, commands:
  DownloadCommands) : DownloadCommands` — decorator on the EXTERNAL
  path only. The registry (Chunk 6) wraps its commands in it; the UI
  calls `DownloadCommands` directly and is never gated.
- Reads the same `mcp_enabled` master switch as the server (D7-13)
  on **every call, no caching** — flipping it OFF mid-session stops
  the next tool call at once. OFF → `AutomationGateClosedException`
  on all 9 methods (incl. the `list()` / `observeBranch()` flows,
  which throw at collection time).
- The switch arrives as a plain `Flow<Boolean>`, not the settings
  object — `:automation` owns no settings access (contracts §8.3)
  and the gate stays unit-testable without DataStore. `:mcp` wires
  `EngineSettings.mcpEnabled` here (Chunk 6).

## T051 — no engine change (done, record only)

The Phase 3 queue API already provides everything the tool layer
needs: `DownloadCommands.startQueue`/`stopQueue` (queue promotion),
`list` (engine summaries), `probe`, `add`, `pause`, `resume`,
`remove`. No `DownloadEngine` method was added, changed, or
re-wired in this chunk. The only engine-surface touch is the
`SourceType.MCP` value on rows created via `toEnqueueRequest`
(pre-existing enum value, contracts §11.2).

## T052 — compile gate (pending — running below)

Command (isolated script `sandbox/run-build-lane7a.sh`, private copy
`sandbox-test-7a`, private Gradle home `gradle-home-7a`, daemon caps
1280m / Kotlin daemon 640m, `--max-workers=1`):

```
sandbox/run-build-lane7a.sh assembleDebug \
  :automation:compileDebugUnitTestKotlin :app:compileDebugUnitTestKotlin
```

Covers: all main compiles (incl. `:app` via assembleDebug) + the
test compiles for the two touched test modules. NO test execution
(tests run once in the combined Phase 6–7 gate).

Result: **GREEN on attempt 6** — `logs/compile-7-1-attempt6.log`,
**BUILD SUCCESSFUL in 2m 54s**, exit 0, 390 actionable tasks
(43 executed, 347 up-to-date), 0 errors. Verified in the log:
`:automation:compileDebugKotlin` UP-TO-DATE (green since attempt 3),
`:automation:compileDebugUnitTestKotlin` + `:app:compileDebugUnitTestKotlin`
both executed, `:app:assembleDebug` executed, APK 93,082,402 bytes
in the sandbox copy.

Attempt history (all in `logs/`):

- Attempt 1 (`compile-7-1.log`): BUILD FAILED 16m 38s —
  `SerialDescriptor` imported from the wrong package
  (`kotlinx.serialization` — it lives in
  `kotlinx.serialization.descriptors`) + `StructureKind.COLLECTION`
  does not exist (a `List` descriptor's kind is `StructureKind.LIST`).
  One root cause, both fixed at once.
- Attempt 2 (`compile-7-1-attempt2.log`): BUILD FAILED 1m 23s —
  `isElementOptional` is the member name (not `isOptional` in 1.9.0)
  + the `add(String)` JsonArrayBuilder extension needs its own
  import. Both fixed at once.
- Attempt 3 (`compile-7-1-attempt3.log`): BUILD FAILED 11m 6s —
  main compile GREEN; only the test file failed: `put(...)` inside
  `buildJsonObject` needs the `put` import, `JsonPrimitive.boolean`
  is not a 1.9.0 member (use `.content.toBoolean()`),
  `encodeToJsonElement` returns `JsonElement` (needs `.jsonObject`
  for the `JsonObject` parameter). All fixed at once.
- Attempt 4 (`compile-7-1-attempt4.log`): died in 7 s after the
  truststore line — Lane 6's test-compile gate was live at the same
  moment (shared truststore refresh collision; the scripts share
  the truststore file). No Gradle output. Waited for Lane 6's build
  (BUILD SUCCESSFUL 11m 38s) before re-running.
- Attempt 5 (`compile-7-1-attempt5.log`): killed mid-build by a
  runtime restart (log stops at
  `:core-engine:bundleLibRuntimeToDirDebug`, 0 `e:` lines, no BUILD
  line, no live process afterwards). Re-run as attempt 6 — compile
  gates are idempotent; nothing was published.
- Attempt 6: GREEN (see above).

**Chunk 5 DONE — T046–T052 ticked (7/7).** spec 011 total now
22/100 ticked (Lane 6 holds 15 of Chunk 0+1; one Chunk 1 item —
the migration test, `migration-test-draft.kt` — still open on
their side, not this lane's scope).
