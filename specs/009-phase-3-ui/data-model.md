# Data Model: Phase 3 — App Shell, Downloads UI, Queues, Scheduler

## 1. Persisted change: schema v3 → v4 (one migration)

One migration `Migration(3, 4)` carries all Phase 3 row changes at once. Room schema v3 (spec 008) has exactly four entities (`downloads`, `segments`, `heal_log`, `host_history`); `downloads.queueId` / `categoryId` already exist as nullable columns with no target tables. This migration gives them targets, adds the queue/scheduler/site/mirror/tag tables, the FTS index, and the new row columns. No destructive fallback, ever.

### 1.1 New tables

**`queues`** (3.4, FR-3.4-01/04)

| Column | Type | Notes |
|---|---|---|
| `id` | INTEGER PK AUTOINCREMENT | |
| `name` | TEXT NOT NULL | "Main", "Synchronization", or custom |
| `isBuiltIn` | INTEGER NOT NULL DEFAULT 0 | 1 for Main / Synchronization |
| `maxConcurrent` | INTEGER NOT NULL DEFAULT 4 | range 1–8, enforced at promotion |
| `scheduleEnabled` | INTEGER NOT NULL DEFAULT 0 | 3.5 |
| `scheduleStartMinutes` | INTEGER NULL | minutes after midnight, once/daily |
| `scheduleStopMinutes` | INTEGER NULL | minutes after midnight |
| `scheduleDays` | INTEGER NULL | bitmask Mon–Sun; NULL = every day |
| `scheduleOnceDate` | INTEGER NULL | epoch ms for a one-off window; NULL = recurring |
| `capEnabled` | INTEGER NOT NULL DEFAULT 0 | 3.5 data cap |
| `capBytes` | INTEGER NULL | N (bytes) per period |
| `capHours` | INTEGER NULL | H (hours) per period |
| `capPeriodStartMs` | INTEGER NULL | start of the current accounting period |
| `capBytesUsed` | INTEGER NOT NULL DEFAULT 0 | bytes actually written in the current period |

Migration seeds Main (`maxConcurrent` 4, no schedule, no cap) and Synchronization (same). Deleting a custom queue moves its rows to Main first (FR-3.4-06) — enforced in the repository, not by a foreign key cascade.

**`categories`** (3.2, FR-3.2-05/06)

| Column | Type | Notes |
|---|---|---|
| `id` | INTEGER PK AUTOINCREMENT | |
| `name` | TEXT NOT NULL | |
| `extensions` | TEXT NOT NULL | comma-separated lowercase extensions (no dots) |
| `targetFolder` | TEXT NOT NULL | MediaStore relative path, e.g. `Download/Video` |
| `isBuiltIn` | INTEGER NOT NULL DEFAULT 0 | 1 for the six built-ins |

Migration seeds General (``, `Download`), Compressed (`zip,rar,7z,tar,gz`, `Download/Compressed`), Documents (`pdf,doc,docx,txt,epub`, `Download/Documents`), Music (`mp3,flac,ogg,m4a`, `Music`), Programs (`apk,exe,msi`, `Download/Programs`), Video (`mp4,mkv,webm,mov`, `Movies`). A row with an unknown extension resolves to General at read time; `categoryId` NULL on a row also reads as General.

**`site_rules`** (3.14, FR-3.14-10)

| Column | Type | Notes |
|---|---|---|
| `host` | TEXT PK | lower-cased host (`Locale.ROOT`) |
| `captureMode` | TEXT NOT NULL | ASK / AUTO / NEVER |
| `folder` | TEXT NULL | override folder (NULL = category folder) |
| `uaProfile` | TEXT NULL | named UA profile (NULL = default) |
| `maxConnections` | INTEGER NULL | per-site connection cap (NULL = policy default) |
| `extraHeadersRef` | TEXT NULL | `CredentialRef` to the stored headers (never a value) |

**`download_mirrors`** (3.14, FR-3.14-08)

| Column | Type | Notes |
|---|---|---|
| `id` | INTEGER PK AUTOINCREMENT | |
| `downloadId` | INTEGER NOT NULL | FK → `downloads.id`, `ON DELETE CASCADE` |
| `url` | TEXT NOT NULL | alternate URL for the same file |
| `priority` | INTEGER NOT NULL | try order, lowest first |

**`download_tags`** (3.10, FR-3.10-03)

| Column | Type | Notes |
|---|---|---|
| `downloadId` | INTEGER NOT NULL | FK → `downloads.id`, `ON DELETE CASCADE` |
| `tag` | TEXT NOT NULL | lower-cased tag |
| PK | (`downloadId`, `tag`) | composite |

**`downloads_fts`** (3.10, FR-3.10-02) — Room FTS4 virtual table over `downloads`: `fileName`, `url`, `host` (derived at index time from the URL, not a new row column). Content is external (`content=downloads`); the index is rebuilt from the truth on demand (Settings → Storage → "Rebuild search index"). It is never a second source of truth: every search result is joined back to the `downloads` row before display.

### 1.2 `downloads` new columns (all in the same migration)

| Column | Type | Notes |
|---|---|---|
| `incognito` | INTEGER NOT NULL DEFAULT 0 | 3.13 — excluded from history/recents/FTS |
| `sequential` | INTEGER NOT NULL DEFAULT 0 | 3.11 — planner serves segments in order |
| `requiresCharging` | INTEGER NOT NULL DEFAULT 0 | 3.14 — "only when" condition |
| `minBatteryPct` | INTEGER NULL | 3.14 — NULL = no battery condition |
| `requiresVpn` | INTEGER NOT NULL DEFAULT 0 | 3.14 — VPN-only |
| `conflictPolicy` | TEXT NOT NULL DEFAULT 'RENAME' | 3.14 — RENAME / OVERWRITE / SKIP |

Existing rows: `queueId` NULL → backfilled to Main in the migration (`UPDATE downloads SET queueId = <main id> WHERE queueId IS NULL`). `categoryId` NULL stays NULL and reads as General. No other existing column changes. `host_history`, `heal_log`, `segments` are untouched.

### 1.3 `EngineSettings` new keys (DataStore, `:core-data`)

| Key | Type / default | Owner |
|---|---|---|
| `theme_mode` | String? (NULL = system; `light` / `dark` / `amoled` / `material_you`) | 3.13 |
| `lite_mode` | Boolean, default false | 3.13 (design-tokens motion rule) |
| `nia_enabled` | Boolean, default false | 3.9 (onboarding offer; automation reads it) |
| `analytics_opt_in` | Boolean, default false | 3.9 / 3.13 |
| `crash_reporting_opt_in` | Boolean, default false (Play vitals only) | 3.9 |
| `app_lock_enabled` | Boolean, default false | 3.13 |
| `hide_filenames_on_lockscreen` | Boolean, default false | 3.13 |
| `auto_delete_enabled` | Boolean, default false | 3.10 |
| `auto_delete_days` | Int, default 30 | 3.10 |
| `auto_delete_files_only` | Boolean, default true | 3.10 |
| `conflict_policy` | String, default `RENAME` | 3.14 |
| `bandwidth_profiles_enabled` | Boolean, default false | 3.14 |
| `day_speed_limit_bps` | Long?, NULL = unlimited | 3.14 |
| `night_speed_limit_bps` | Long?, NULL = unlimited | 3.14 |
| `night_start_hour` | Int, default 0 | 3.14 |
| `night_end_hour` | Int, default 6 | 3.14 |
| `doh_enabled` | Boolean, default false | 3.14 |
| `doh_endpoint` | String?, NULL = none configured | 3.14 |

No new key is read by the engine per read; settings are observed as Flows and applied at the next acquire / promotion / evaluation, as in 2.5. The 2.5/2.10/2.11 keys are unchanged.

### 1.4 Row states touched by this spec

- `WAITING_LIMIT` wakes (3.5): entered when a queue's cap is spent, exited at the next period. The 008 statement that it stays dormant is superseded here.
- `WAITING_NETWORK` gains reasons without a new state (3.14): `CHARGING_REQUIRED`, `BATTERY_LOW`, `THERMAL_LIMIT`, `VPN_REQUIRED` (the 2.11 state, the 2.11 rule engine).
- `FAILED` gains reason `FILE_EXISTS` (3.14 Skip) and `HTTP_AUTH_FAILED` (3.14 wrong site credential; `FTP_AUTH_FAILED` already exists from 2.9).
- No other state is added. `QUEUED` rows with a future `nextRetryAt` keep the 2.4 rule.

## 2. In-memory structures (never persisted)

### 2.1 `DownloadCommands` (new, `:automation`, 3.8)

Interface + implementation: `list(filters): List<DownloadSummary>`, `add(request): Long`, `pause(ids)`, `resume(ids)`, `remove(ids, deleteFiles: Boolean)`, `startQueue(queueId)`, `stopQueue(queueId)`. Writes go through the engine + repositories; reads come from repositories. No settings access in the interface (FR-3.8-08) — enforced by an architecture test.

### 2.2 Queue dispatcher promotion (changed, `:core-engine`, 3.4)

The existing supervisor promotion reads the queue query (FR-3.4-03) and the queue's `maxConcurrent`. Promotion is the only place concurrency is enforced. No in-memory queue list exists.

### 2.3 Scheduler evaluation (new, `:app`, 3.5)

Pure evaluation over queue rows + clock: `nextWindowStart(queue, now)`, `isWindowOpen(queue, now)`, `capSpent(queue, now)`. Side effects (scheduleChunk / setExact / cancelChunk) go through `WorkChunkHost` / `ExactAlarmHost` — the scheduler never calls the engine directly. Cap accounting is a Room write (`capBytesUsed`, `capPeriodStartMs`) in the same transaction as the checkpoint that records the bytes.

### 2.4 Presence + interaction timer (changed, `:app`, 3.7)

`AppPresenceProvider` (existing, 2.5) gains the interaction timer: last-interaction timestamp, updated from the app's lifecycle + a lightweight activity callback. Away = screen OFF, or 1 minute without interaction. The timer lives in `:app`; the engine only reads `PresenceProvider.isPresent`.

### 2.5 Preview playback state (new, `:feature-downloads`, 3.11)

Media3 `ExoPlayer` instance owned by the detail/preview screen's ViewModel, released when the screen leaves. Player state is UI-only and never persisted. Sequential playback reads the `.part`-adjacent published file only after publish; it never reads a `.part` directly.

### 2.6 Widget + tile state (new, `:app`, 3.12)

Glance widget state (`activeDownloads: List<WidgetRow>`) derived from `observeAll()`, coalesced (5 s). The `TileService` reads `DownloadCommands` state on tile update; no state is persisted in the tile.

## 3. Events

- `DownloadEvent` is unchanged (2.2 `Progress.segmentRanges` is what the detail screen draws).
- New UI-only events (never persisted): `WindowOpened(queueId)`, `WindowClosed(queueId)`, `CapSpent(queueId, bytesUsed, capBytes)`, `CapReset(queueId)`, `MirrorTried(downloadId, url, outcome)`, `RebuildSurfaced(downloadId)` (3.12 handoff — the downloads screen reflects a Doctor rebuild; the fact comes from the HealLog, not a new event bus).
- HealLog gains event kinds: `WINDOW_OPEN`, `WINDOW_CLOSE`, `CAP_SPENT`, `CAP_RESET`, `MIRROR_TRIED`, `MIRROR_SKIPPED`, `REBUILD_SURFACED`, `BATCH_PROBE_FAILED`.

## 4. State transitions added by this spec

- `RUNNING → WAITING_LIMIT` when the queue cap is spent (3.5); `WAITING_LIMIT → QUEUED` at the next period (auto, no user tap — the cap paused it, not a crash).
- `RUNNING → WAITING_NETWORK` with new reasons `CHARGING_REQUIRED` / `BATTERY_LOW` / `THERMAL_LIMIT` / `VPN_REQUIRED` (3.14, evaluated by the 2.11 policy engine); exit on condition met (staggered backoff, the 2.11 rule).
- `QUEUED → RUNNING` promotion now reads `queueId` + `priority` + `maxConcurrent` (3.4); a row whose queue was deleted is re-pointed to Main before promotion.
- No transition bypasses the state machine; the `DownloadStateMachine` transition table gains exactly these rows.

## 5. Recovery additions

- Recovery leaves `WAITING_LIMIT` rows in `WAITING_LIMIT` (clamped to trusted offsets, like PAUSED); it never auto-starts them and never resets a cap period.
- Recovery re-points rows whose `queueId` no longer exists to Main (defensive; the repository already prevents it on delete).
- The Doctor's reconcile (2.12) is unchanged; the downloads screen surfaces a rebuild from the HealLog (`DB_CORRUPT` → `DB_REBUILD`, outcome `RECOVERED`/`FAILED`) on the affected rows (handoffs.md §4) — the row shows "rebuilt" state text, never a silent ordinary row.
- Backup/restore (3.14) restores rows as QUEUED with fresh ids; `segments` are not restored (a restored download re-probes and re-downloads from scratch — stated in the restore report, never hidden).
