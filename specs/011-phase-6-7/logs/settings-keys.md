# EngineSettings keys — Phase 6–7 (T005)

**Date**: 2026-11-29 (Lane 6) | **Implementation**: T015 (Chunk 1)

The spec lists 7 keys (data-model.md §1.5). **Six are new; `nia_enabled` already
exists** (`EngineSettings.kt:122` interface + `:378` impl, default `false`) — it is
NOT re-added. All keys live in the existing `EngineSettings` interface +
`DataStoreEngineSettings` (same pattern as the existing keys). No new DataStore file.

| Key | Type | Default | Rule |
|---|---|---|---|
| `nia_enabled` | Boolean | `false` | EXISTS — NIA master toggle (FR-600). Missing key reads as OFF. |
| `mcp_enabled` | Boolean | `false` | NEW — MCP server master switch (FR-724). Missing key reads as OFF. Same switch as the automation gate (D7-13). |
| `mcp_auto_off_minutes` | Int | `30` | NEW — auto-off timer (FR-724/FR-712). Range 5–480; out-of-range clamps on write. |
| `ai_perm_downloads` | Boolean | `false` | NEW — permission category Downloads (FR-761). |
| `ai_perm_queue` | Boolean | `false` | NEW — permission category Queue (FR-761). |
| `ai_perm_browser` | Boolean | `false` | NEW — permission category Browser (FR-761). |
| `mcp_last_pairing_at` | Long? | `null` | NEW — epoch ms of the last successful pairing (shown in the connected-state UI; `null` = never paired). Informational only, never a security input. Nullable-Long pattern follows the existing nullable keys (`lastChunkDownloadIds: Flow<String?>` — `null` removes the key, non-null writes it). |

Preference key names are the exact strings above (`mcp_enabled`,
`mcp_auto_off_minutes`, `ai_perm_downloads`, `ai_perm_queue`, `ai_perm_browser`,
`mcp_last_pairing_at`).
