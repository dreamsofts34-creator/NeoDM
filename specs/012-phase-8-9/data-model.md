# Data Model: Phase 8 Hardening + Phase 9 Torrent

**Feature**: `012-phase-8-9` | **Date**: 2026-11-27
**Spec**: `spec.md` | **Plan**: `plan.md` | **Research**: `research.md`

Phase 8 needs **no migration** (the checkpoint optimisation changes code, not rows). Phase 9 carries one Room migration (v3 → v4): torrent columns on `downloads`, one new table `torrent_files`, and `Transport.TORRENT`. libtorrent resume data is a file in app-private storage, not a table. Everything else reuses the Phase 1–2.13 model unchanged (`downloads`, `segments`, `host_history`, `heal_log`, `DownloadStatus`, `SegmentState`).

## 1. Persisted change: schema v3 → v4 (Phase 9 only)

### 1.1 `downloads` new columns

| Column | Type | Default | Rule |
|---|---|---|---|
| `torrentInfoHash` | `TEXT` (nullable) | `NULL` | Torrent info-hash (hex, v1 or v2). NULL = not a torrent. Set at intake; never changes. |
| `torrentFileSelection` | `TEXT` (nullable) | `NULL` | JSON array of selected file indices (e.g. `[0,2]`). NULL = all files selected (the default). Kept in sync with `torrent_files.selected`. |
| `torrentSeedRatioLimit` | `REAL` (nullable) | `NULL` | Opt-in seeding ratio cap. NULL = seeding OFF for this torrent (default). |
| `torrentSeedTimeLimitMin` | `INTEGER` (nullable) | `NULL` | Opt-in seeding time cap, minutes. NULL = no time cap (ratio cap still applies if set). |
| `torrentWifiOnly` | `INTEGER NOT NULL` | `1` | Per-torrent Wi-Fi-only flag. 1 = Wi-Fi only (the torrent default — distinct from the HTTP `wifiOnly` column, which defaults 0). Evaluation is row OR global (`torrent_wifi_only_global`). |
| `torrentTotalPieces` | `INTEGER` (nullable) | `NULL` | Piece count from metadata. NULL until metadata arrives. Display + Doctor input only. |
| `torrentCompletedPieces` | `INTEGER` (nullable) | `NULL` | Pieces verified complete. Updated from session alerts (throttled: at most once per second, never per piece). NULL until metadata arrives. |

- Entity: `DownloadEntity` gains the seven fields above with Kotlin defaults matching the column defaults.
- Migration `Migration(3, 4)`: one `ALTER TABLE downloads ADD COLUMN …` per column (seven statements) + `CREATE TABLE torrent_files …` (§1.2), registered in `DataModule.provideDatabase` via `.addMigrations(...)`. Database version becomes 4; the regenerated schema JSON (`4.json`) is committed under `core-data/schemas/` alongside `1.json`/`2.json`/`3.json`. No destructive fallback.
- Existing columns reused unchanged: `speedLimitBytesPerSec` (2.5 — the per-download cap also caps a torrent, enforced by the arbiter), `wifiOnly`, `allowMetered` (2.11 — the HTTP flags; torrent evaluation uses `torrentWifiOnly` OR the torrent global, not these), `retryCount`, `queueRetryCount`, `nextRetryAt`, `errorReason`, `expectedHash`, `actualHash`, `transport`, `transferKind` (`TORRENT` already exists), `status`, `publishState`, `publishedUri`, `referrer`, `fileName`, `totalBytes`, `etag`.
- `Transport` enum gains `TORRENT` (`DownloadStatus.kt`). Room stores the enum as TEXT (verify the converter at implement time); a new enum value is not a schema change and needs no migration beyond the v3 → v4 already planned.

### 1.2 New table: `torrent_files` (9.2, FR-909)

| Column | Type | Rule |
|---|---|---|
| `downloadId` | `INTEGER NOT NULL` | FK → `downloads.id`, `CASCADE` on delete. Part of the composite PK. |
| `fileIndex` | `INTEGER NOT NULL` | Index inside the torrent. Part of the composite PK. |
| `path` | `TEXT NOT NULL` | Path inside the torrent (display + publish target). |
| `sizeBytes` | `INTEGER NOT NULL` | File size, bytes. |
| `selected` | `INTEGER NOT NULL` | 1 = download this file, 0 = skip. Default 1. |
| `downloadedBytes` | `INTEGER NOT NULL` | Bytes of this file verified complete. Default 0. Updated from session alerts (throttled, same as `torrentCompletedPieces`). |

- Exactly one torrent-files table exists. The file list is written at metadata arrival and updated from session alerts; the selection is written by the file-picker flow and read back on restart.
- `torrentFileSelection` (§1.1) and `torrent_files.selected` are the same fact in two places by design: the JSON column is the intake-time snapshot (cheap to read for the queue), the table is the live per-file state. The write path updates both in one transaction; a reader that finds them disagreeing treats the table as truth and the JSON as stale (the disagreement is a defect to log, never to silently "fix" by overwriting the table).

### 1.3 NOT persisted in Room (session state only)

| Item | Where it lives | Why not Room |
|---|---|---|
| libtorrent resume data (piece bitmap, peer state) | App-private storage, `:feature-torrent` (`TorrentResumeStore`) | libtorrent owns the format; duplicating the bitmap in Room would drift (research Decision 9.2-1). |
| Peer list, tracker status, live piece map | In-memory session state, exposed as Flow | Ephemeral by nature; the persisted `torrentCompletedPieces` is the durable summary. |
| Arbiter state (HTTP actual rate, torrent limit) | In-memory (`RateArbiter`) | Recomputed every second; nothing to persist. |
| Checkpoint coordinator state | In-memory (per-download tick) | The durable output is the Room offset commit itself. |

### 1.4 EngineSettings new keys (9.2 + 8.4)

| Key | Type | Default | Rule |
|---|---|---|---|
| `torrent_enabled` | Boolean | `false` | Feature flag (FR-920). OFF until the 9.1 gate passes. Only the user in-app can change it. |
| `torrent_wifi_only_global` | Boolean | `true` | Global torrent Wi-Fi-only (FR-919). |
| `torrent_seed_enabled` | Boolean | `false` | Global seeding opt-in (FR-917). Per-torrent caps still apply. |
| `torrent_seed_ratio_limit` | Float | `1.0` | Default ratio cap when seeding is opted in (FR-917). |
| `torrent_seed_time_limit_min` | Int | `60` | Default time cap, minutes (FR-917). 0 = no time cap. |
| `torrent_min_guaranteed_bps` | Long | `65536` (64 KiB/s) | Minimum guaranteed torrent share (FR-914). |

- All keys live in `EngineSettings` (DataStore, same pattern as the 2.5/2.10/2.11 keys); the engine reads the Flow and reacts to changes; only the UI writes through the setter. No key is readable or writable via MCP/remote (no Settings access via MCP).
- No 8.4 key is needed: signing, versioning, and R8 live in build-logic/Gradle, not in DataStore.

## 2. In-memory structures

- **CheckpointCoordinator (8.1):** per-download, per-tick: the set of active segments + their pending offsets; one `force()` on the shared `.part` file + one Room transaction carrying all offsets. Created at RUNNING entry, dropped when the download leaves RUNNING. Never persisted (its output is the commit).
- **RateArbiter (9.2):** the single global bucket (token bucket, same math as 2.5: capacity = max(rate, 32 KiB), `nanoTime` refill); measured HTTP actual rate (1 s window); torrent `download_rate_limit` (recomputed 1 s); per-download torrent caps. In-memory only.
- **TorrentSession (9.2):** one libtorrent session per app process (not per torrent — libtorrent multiplexes torrents in one session); torrent handles keyed by download id; alert pump batched at 1 s (never one JNI call per piece/alert).

## 3. Migration safety

- v3 → v4 is additive only (new columns with defaults, one new table, one enum value). No column is renamed, removed, or retyped. Old databases migrate without data loss; a v4 database is never opened by a v3 build (Play staged rollout handles the version skew — the rollout stops on crash-free breach, FR-830).
- The `MigrationTest` covers: v3 → v4 migrates with existing rows intact (torrent columns default correctly, `torrentWifiOnly = 1` on old rows is harmless — old rows are not torrents and `torrentInfoHash` is NULL, so the flag never evaluates); `torrent_files` FK cascade deletes with its download; the schema JSON `4.json` matches the migrated schema.
