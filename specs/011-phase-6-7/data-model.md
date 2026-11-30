# Phase 6–7 — Data Model

**Feature**: 011-phase-6-7 | **Date**: 2026-11-27
**Spec**: `specs/011-phase-6-7/spec.md` | **Plan**: `specs/011-phase-6-7/plan.md` | **Research**: `specs/011-phase-6-7/research.md`

One Room migration (v3→v4) carrying three new tables and no changes to existing tables, plus seven new `EngineSettings` keys. Nothing else persisted changes.

## 1. Persisted change: schema v3 → v4 (one migration)

`MIGRATION_3_4` is explicit-only, never destructive: three `CREATE TABLE` statements, no `ALTER TABLE` on existing tables, no data movement. `NeoDMDatabase` version becomes 4; schema `4.json` is generated and committed. The migration test asserts: v3 database (seeded with downloads/segments/heal_log/host_history rows) migrates to v4 with all rows intact, the three new tables present and empty, and no other table touched.

### 1.1 New table: hash_index (6.3)

| Column | Type | Default | Rule |
|---|---|---|---|
| `sha256` | TEXT NOT NULL | — | Primary key. Whole-file SHA-256 hex (lowercase, 64 chars) of a completed download. |
| `downloadId` | INTEGER NOT NULL | — | FK to `downloads.id` (no FK constraint enforced in Room here — the row survives download-row deletion; a deleted download's hash row is pruned by the 6.3 prune job, not by cascade). |
| `sizeBytes` | INTEGER NOT NULL | — | Total bytes of the completed file. |
| `partialHash` | TEXT NOT NULL | — | Hex of SHA-256(first chunk ‖ last chunk). Chunk = the first and last 64 KiB of the file (or the whole file if smaller). This is the pre-add duplicate signal; the whole-file `sha256` is the exact signal. |

- Entity: `HashIndexEntity` in `:core-data`. DAO: `HashIndexDao` — `getBySha(sha256)`, `getByPartial(partialHash, sizeBytes)`, `upsert`, `prune(downloadIds)`, `deleteBySha`.
- Written at completion (single pass with the 2.7 verify — the SHA-256 is already computed; the partial hash is computed from the already-read first/last chunk bytes, no extra read pass).
- Read at add time: cheap checks first (URL, name+size), then partial-hash lookup after the user confirms add.
- Scope rule (G-23): the index covers only the app's own downloads. Never a device-wide scan, never a MediaStore read.

### 1.2 New table: paired_devices (7.5)

| Column | Type | Default | Rule |
|---|---|---|---|
| `id` | TEXT NOT NULL | — | Primary key. Device id (random, generated at pairing; format `dev_<32 hex chars>`). |
| `displayName` | TEXT NOT NULL | — | Human name shown in the connected-state UI (client-supplied, e.g. "Muse", "Laptop — Claude Code"; sanitized, max 64 chars). |
| `tokenRef` | TEXT NOT NULL | — | `CredentialRef` alias only. The per-device token itself is stored encrypted in the Phase 3.6 Keystore+Tink store and NEVER appears in this column, any log, or any error string. |
| `transport` | TEXT NOT NULL | — | `LAN` or `RELAY` — which transport the device paired over (informational; the token works on both). |
| `createdAt` | INTEGER NOT NULL | — | Epoch ms of pairing. |
| `lastSeenAt` | INTEGER NOT NULL | — | Epoch ms of the last successful authenticated call. Updated on use, not on every poll. |

- Entity: `PairedDeviceEntity` in `:core-data`. DAO: `PairedDeviceDao` — `get(id)`, `getAll()`, `upsert`, `delete(id)`, `revokeAll()`.
- Revocation = delete the row + delete the `CredentialRef` entry. A deleted row means the token is refused at once (the permission check reads the table on every call — no caching of revocation).
- The `paired_devices` table is the one pairing store for both transports (Decision 7-1). There is no second pairing table.

### 1.3 New table: audit_log (7.8)

| Column | Type | Default | Rule |
|---|---|---|---|
| `id` | INTEGER NOT NULL | autoGenerate | Primary key. |
| `ts` | INTEGER NOT NULL | — | Epoch ms of the completed call. |
| `callerId` | TEXT NOT NULL | — | Paired device id, or `UNPAIRED` for refused pre-auth attempts (rate-limited pairing attempts are logged here too, with tool `pairing`). |
| `tool` | TEXT NOT NULL | — | Tool name (`list_downloads`, `browser_open`, …) or `pairing`. |
| `argsRedacted` | TEXT NOT NULL | — | JSON of the call arguments with secrets redacted at write time (no credential, no token, no URL-with-credentials). Empty object `{}` when there are no safe args to record. |
| `outcome` | TEXT NOT NULL | — | `OK` / `REFUSED:<reason>` / `ERROR:<code>`. The reason code is one of the typed errors (gate, permission, validation, relay, engine). |

- Entity: `AuditLogEntity` in `:core-data`. DAO: `AuditLogDao` — `insert`, `recent(limit)` (newest-first), `insertAndPrune` (insert + delete oldest beyond 500 rows, same pattern as `HealLogDao`).
- Ring buffer, 500 rows (Decision 7-8). Separate table from `heal_log` — different purpose, different readers.
- Write rule: the write is fire-and-forget and MUST NEVER break the tool call (FR-776). A failed write is counted (in-memory counter, exposed in the audit-log screen as "N writes failed"), never thrown.
- Retention: rows are pruned by count only (500), not by age. No export of the log leaves the device except the diagnostics export (which redacts the same way).

### 1.4 Existing tables: untouched
- `downloads`, `segments`, `heal_log`, `host_history` — no column added, no column changed, no data moved by `MIGRATION_3_4`.
- `host_history` is read-only for 6.1 (Decision 6-2). No new writers, no new columns.
- `downloads.sourceType` already includes `MCP` (enum value exists since Phase 1) — downloads added via MCP are tagged `MCP` with no schema change.

### 1.5 EngineSettings new keys (DataStore)

| Key | Type | Default | Rule |
|---|---|---|---|
| `nia_enabled` | Boolean | `false` | NIA master toggle (FR-600). Missing key reads as OFF. |
| `mcp_enabled` | Boolean | `false` | MCP server master switch (FR-724). Missing key reads as OFF. |
| `mcp_auto_off_minutes` | Int | `30` | Auto-off timer (FR-724/FR-712). Range 5–480; out-of-range clamps. |
| `ai_perm_downloads` | Boolean | `false` | Permission category Downloads (FR-761). |
| `ai_perm_queue` | Boolean | `false` | Permission category Queue (FR-761). |
| `ai_perm_browser` | Boolean | `false` | Permission category Browser (FR-761). |
| `mcp_last_pairing_at` | Long? | `null` | Epoch ms of the last successful pairing (shown in the connected-state UI; `null` = never paired). Informational only, never a security input. |

- All keys live in the existing `EngineSettings` interface + `DataStoreEngineSettings` (same pattern as the 11 existing keys). No new DataStore file.
- Permission toggles are DataStore (settings), not Room — they are user preferences, and the permission check reads them on every tool call (no caching of a revoked permission).

### 1.6 Row states touched by this spec

| Row / state | Touched by | How |
|---|---|---|
| `downloads.status` | 7.1/7.6 | `DownloadCommands` drives the same transitions as the UI (no new states; no new transition-table entries). |
| `downloads.sourceType` | 7.1/7.6 | `MCP` value used for MCP-added downloads; no other change. |
| `host_history.*` | 6.1 (read) | Read-only. No writes from 6.1. |
| `hash_index` rows | 6.3 | Written at completion; read at add; pruned when the download row is deleted. |
| `paired_devices` rows | 7.5 | Written at pairing; deleted at revoke/disconnect; `lastSeenAt` updated on use. |
| `audit_log` rows | 7.8 | Appended on every AI action (including refusals); pruned to 500. |
| Link health verdict | 6.4 | In-memory + list indicator only — NOT a Room table. The verdict is recomputed by the worker; persisting it would go stale. (If a later phase needs history, it adds a table then, not now.) |

## 2. In-memory structures (never persisted)

### 2.1 AdaptiveController (6.1)
| Field | Type | Rule |
|---|---|---|
| `currentConnections` | Int | Live count for the running download; starts at the `host_history` starting count. |
| `windowThroughput` | Double | Windowed average bytes/s over the last evaluation window (never single samples). |
| `flatWindows` | Int | Consecutive evaluations with no marginal gain; ≥2 blocks adding a connection. |
| `backoffUntilMs` | Long | Epoch ms until which no new connection opens after a 429; 0 when clear. |
| `lastDecisionReason` | String | One-line reason for the last decision (explainability, FR-605). |

- Pure policy object in `:core-engine`. Takes measurements in, returns a count decision + reason. No I/O, no Room, no clock except through an injected `Clock` (testability seam).

### 2.2 Suggestion (6.2)
| Field | Type | Rule |
|---|---|---|
| `suggestedName` | String | Cleaned filename (or the original when nothing to clean). |
| `suggestedFolder` | String? | Category/folder suggestion, or null when no category exists yet. |
| `suggestedCategory` | String? | Category id, or null. |
| `reason` | String | One-line reason ("removed site suffix", "episode pattern kept", …). |

- Pure function of (URL, Content-Disposition, page title?, MIME, extension, domain). No I/O. Display-only; persisted only when the user confirms the add.

### 2.3 DuplicateCheck (6.3)
| Field | Type | Rule |
|---|---|---|
| `verdict` | enum | `NO_MATCH` \| `SAME_URL` \| `SAME_NAME_SIZE` \| `PARTIAL_HASH_MATCH` \| `EXACT_MATCH` |
| `matchedDownloadId` | Long? | The existing download, when matched. |
| `matchedDate` | Long? | Its completion date, for the warning text. |

- Pure result type. The network part (two ranged requests) lives in the duplicate-check use case, not in this type.

### 2.4 ToolCall (7.1/7.3)
| Field | Type | Rule |
|---|---|---|
| `tool` | String | Tool name from the registry. |
| `args` | JsonObject | Validated against the code-generated JSON Schema before execution. |
| `callerId` | String | Paired device id. |
| `category` | enum | Downloads \| Queue \| Browser — for the permission check. |

### 2.5 McpSession (7.3/7.4)
| Field | Type | Rule |
|---|---|---|
| `transport` | enum | `LAN` \| `RELAY`. |
| `deviceId` | String | Paired device id. |
| `connectedAtMs` | Long | Session start; drives the auto-off timer. |
| `lastActivityMs` | Long | Last tool call; the auto-off timer uses max(connectedAt, lastActivity) + `mcp_auto_off_minutes`. |

- In-memory only. No session table — a restart drops sessions; the client reconnects and re-authenticates with its token.

### 2.6 PairingState (7.5)
| Field | Type | Rule |
|---|---|---|
| `key` | String | Single-use pairing key (cryptographically random, 128 bits, base64url). |
| `expiresAtMs` | Long | `now + 10 min`. |
| `used` | Boolean | Set on first successful pairing; reuse rejected. |

- In-memory only (a restart invalidates an unclaimed key — the UI offers a fresh one). The per-device token is the persisted part, in the Keystore+Tink store + `paired_devices` row.

## 3. Events
Existing `DownloadEvent` values are reused unchanged (Progress, state transitions, errors). New event use:
- `DownloadEvent` gains no new values in this spec; the NIA controller's decisions are exposed through the existing progress event's reason field where surfaced (or a debug-only log — never a new user-facing event type).
- The health worker posts its verdicts to the existing notification path (7.8 honest-limits note: only meaningful events, grouped, quiet-hours aware — the 6.4 warning uses it, never a new channel).

## 4. State transitions added by this spec
None. No new `DownloadStatus` values, no new transition-table entries:
- `DownloadCommands` drives the existing transitions (QUEUED → RUNNING → PAUSED/COMPLETED/FAILED, etc.).
- The MCP server being ON/OFF is app state, not download state.
- Link health verdicts (HEALTHY/DEAD/UNKNOWN/NOT_CHECKED) are list-indicator states, not download states — a DEAD link's download row stays QUEUED/PAUSED until the user acts.

## 5. Recovery additions
- The v3→v4 migration runs inside the existing migration path (explicit-only). A failed migration fails safe exactly like the 2.3 corrupt-DB path (Doctor, `DB_CORRUPT`, nothing deleted) — no new recovery code.
- `paired_devices` and `audit_log` are rebuilt from scratch on a corrupt-DB rebuild (same journal-snapshot rules as 2.12): paired devices are NOT restored from the snapshot (a rebuild drops pairings — the user re-pairs; recorded honestly in the rebuild notice). The audit log is not restored either (it is a record, not state).
- Boot/recovery never auto-starts the MCP server and never auto-enables NIA (same never-auto-start rule as 2.8/T048). Both gates stay OFF until the user enables them in-app.
