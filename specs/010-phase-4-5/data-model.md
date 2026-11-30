# Data Model: Phases 4–5 Combined — Browser Module + Extractor Module

**Feature**: `010-phase-4-5` | **Date**: 2026-11-27
**Spec**: `spec.md` | **Plan**: `plan.md` | **Research**: `research.md`

One Room migration (v3 → v4) carrying the main-DB changes for both phases, one new separate `browser.db` (version 1, `:browser` process only), new DataStore keys, and the in-memory structures. Everything else reuses the Phase 1–2.4 model unchanged (`downloads` columns — the 4.2 request extension needs no row change — `segments`, `DownloadStatus`, `TransferKind.PLAYLIST`, `SourceType.BROWSER/EXTRACTOR`).

## 1. Persisted change: schema v3 → v4 (one migration)

### 1.1 No `downloads` column changes

The 4.2 handoff needs `referrer`, `cookieRef`, `userAgent`, `sourceType` on the enqueue call — all four columns already exist on `DownloadEntity` (verified in code). `EnqueueRequest` gains the four optional fields (research Decision 4-2); the row is untouched. Playlist downloads reuse the existing columns: `transferKind=PLAYLIST`, `transport=HTTP` (or FTP/FTPS where the manifest is served so — the transport is chosen by scheme, as today), `totalBytes` nullable (unknown until the manifest gives a total, and still nullable for live playlists), `expectedHash`/`actualHash` as today (the remuxed file is what gets hashed at publish).

- Migration `Migration(3, 4)`: `CREATE TABLE playlist_segments …` + `CREATE TABLE site_rules …` only. Database version becomes 4; the regenerated schema JSON is committed under `core-data/schemas/`. No destructive fallback.

### 1.2 New table: `playlist_segments` (5.3, FR-518)

| Column | Type | Rule |
|---|---|---|
| `downloadId` | `INTEGER NOT NULL` | FK → `downloads.id` (cascade delete: cancelling a playlist download deletes its segments). Part of the composite PK. |
| `segmentIndex` | `INTEGER NOT NULL` | 0-based index in the playlist. Part of the composite PK. |
| `url` | `TEXT NOT NULL` | Resolved absolute segment URL (relative/redirecting URLs resolved at parse time, FR-510). |
| `byteRange` | `TEXT` (nullable) | `start-end` for `EXT-X-BYTERANGE` / DASH byte-range segments; NULL = whole resource. |
| `keyRef` | `TEXT` (nullable) | Opaque reference to the segment's AES-128 key material (never the key value — keys are fetched per segment and held in memory only, or via `CredentialRef` where they need persistence). NULL = unencrypted. |
| `initSegmentRef` | `TEXT` (nullable) | Reference to the init segment (`EXT-X-MAP` / DASH init) this segment needs; NULL = none. |
| `tempFile` | `TEXT NOT NULL` | Temp file path for this segment (beside the `.part`, named by index). Deleted on cancel/complete. |
| `state` | `TEXT NOT NULL` | `PENDING` / `RUNNING` / `DONE` / `FAILED` (same vocabulary as `SegmentState`). |
| `durationMs` | `INTEGER` (nullable) | Segment duration from the manifest; NULL when the manifest gives none. Drives progress/ETA. |

- Resume is segment-level: a finished segment is never re-fetched (FR-520, byte-count proof in the gate). The table is the single source of truth for playlist progress; the journal snapshot (2.12) is a rebuild source only.
- Live playlists (no `ENDLIST`): segments append as the playlist grows; the row carries a `liveRecording` flag (see §1.5 — a `downloads` column IS needed for this one flag; see below).

### 1.3 New table: `site_rules` (4.10, FR-477)

| Column | Type | Rule |
|---|---|---|
| `host` | `TEXT PRIMARY KEY` | Lower-cased URL host. One row per host. |
| `captureMode` | `TEXT NOT NULL` | `ASK` / `AUTO` / `NEVER` — what happens when this site offers a download. Default `ASK`. |
| `folderRef` | `TEXT` (nullable) | Destination folder reference for this site's downloads; NULL = default. |
| `uaProfile` | `TEXT` (nullable) | UA profile name for this site; NULL = default UA. |
| `maxConnections` | `INTEGER` (nullable) | Per-site connection cap; NULL = tier default. Clamped to the tier ceiling — a site rule never raises the cap above what the tier allows. |
| `extraHeadersRef` | `TEXT` (nullable) | Opaque reference to extra headers for this site (never header values). |

- The browser reads site rules over IPC (via `BrowserBridge`); it never opens the main Room DB (FR-478).

### 1.4 `downloads`: one new column for live playlists (5.3, FR-511)

| Column | Type | Default | Rule |
|---|---|---|---|
| `liveRecording` | `INTEGER NOT NULL` | `0` | 1 = this playlist download is a record-until-stop recording of a live playlist (no `ENDLIST`); 0 = bounded playlist. Decided before the download starts (picker), never changed mid-download. |

- This is the ONLY `downloads` column change in v4. Migration adds it with `ALTER TABLE downloads ADD COLUMN liveRecording INTEGER NOT NULL DEFAULT 0`.

### 1.5 New DataStore keys (4.5, 4.6, 4.7, 4.9, 4.11)

| Key | Type | Default | Rule |
|---|---|---|---|
| `browser_enabled` | Boolean | `false` | Feature flag (4.11, FR-479). Flips to `true` only when the release gate passes. |
| `ad_blocker_enabled` | Boolean | `true` | Blocker on/off (4.5, FR-433). Per-site off lives in `site_settings` (`browser.db`), not here. |
| `search_engine` | String | `"google"` (id) | Choosable search engine (4.6, FR-435). The engine list is data, not code. |
| `search_suggest_enabled` | Boolean | `false` | Search-engine suggest opt-in (4.6, FR-435). Off by default — no keystroke leaves the device unless the user opts in. |
| `https_only_mode` | Boolean | `false` | HTTPS-only mode (4.7, FR-453). Fallback tells the user. |
| `data_saver_enabled` | Boolean | `false` | Lite mode (4.9, FR-470). Images blocked when on. |
| `default_ua_profile` | String (nullable) | `NULL` | Default UA profile (4.7/4.9). NULL = system default. |

- All keys live in `EngineSettings` (same pattern as 2.5/2.10/2.11: the engine/browser reads the Flows and reacts; only the UI writes through the setters). Phase 3 Settings UI writes them; this spec defines the keys only.

## 2. `browser.db` — separate database, `:browser` process only (4.8, FR-464)

A new Room database, version 1, in `:feature-browser`, opened ONLY by the `:browser` process. Two processes must never open one Room DB (architecture §3) — that is why this is a second database, and why it holds browser data only, never download state.

| Table | Columns | Rule |
|---|---|---|
| `tabs` | `id` (TEXT PK), `url`, `title`, `favicon` (BLOB, small), `snapshot` (BLOB, small thumbnail), `scrollX/scrollY` (INTEGER), `formState` (TEXT, JSON), `profile` (TEXT: `NORMAL`/`INCOGNITO`), `groupId` (TEXT, nullable), `pinned` (INTEGER 0/1), `lastActiveAt` (INTEGER), `suspended` (INTEGER 0/1) | One row per tab. Incognito tabs are rows here with `profile=INCOGNITO` — but their cookies/history live in the incognito `Profile`, never in this DB; closing the session deletes the rows AND the profile. |
| `bookmarks` | `id` (TEXT PK), `parentId` (TEXT, nullable — NULL = root), `title`, `url` (nullable — NULL = folder), `position` (INTEGER), `createdAt` (INTEGER) | Tree by `parentId`; folders are rows with NULL url. HTML import/export round-trips this tree exactly. |
| `history` | `id` (INTEGER PK autoincrement), `url`, `title`, `visitedAt` (INTEGER, indexed), `visitCount` (INTEGER) | Indexed on `visitedAt` (desc) for paged queries; 50k rows must keep omnibox suggestions in budget. Range-clear deletes by `visitedAt` range. |
| `reading_list` | `id` (TEXT PK), `url`, `title`, `mhtmlPath` (TEXT), `savedAt` (INTEGER) | Offline MHTML file path; the file lives in app-private storage. |
| `permissions_per_site` | `host` (TEXT PK, lower-cased), `camera`/`microphone`/`location`/`notifications` (TEXT: `ASK`/`ALLOW`/`DENY`, default `ASK`) | Per-site permission memory (4.7, FR-446). Camera/mic/location never default to ALLOW. |
| `site_settings` | `host` (TEXT PK, lower-cased), `javaScriptEnabled` (INTEGER 0/1, default 1), `thirdPartyCookies` (INTEGER 0/1, default 0), `desktopMode` (INTEGER 0/1, default 0), `textZoom` (INTEGER, default 100), `adBlockerOff` (INTEGER 0/1, default 0) | Per-site settings (4.7/4.9). `adBlockerOff` is per-site; the global toggle is the DataStore key in §1.5. |
| `search_engines` | `id` (TEXT PK), `name`, `searchUrl` (with `%s`), `suggestUrl` (nullable), `isBuiltIn` (INTEGER 0/1) | Choosable engines (4.6, FR-435). User-added engines are rows; built-ins are seeded. |

- Schema JSON committed under the browser module's schemas dir. `browser.db` is excluded from backup (`allowBackup=false` already set app-wide; the DB holds URLs/history — it never goes to cloud backup).

## 3. In-memory structures (never persisted)

- **Tab live/suspended state**: which tabs currently hold a live WebView (capped by `DeviceProfile.browserTabs`); the suspension order (LRU, pinned last). Rebuilt from `browser.db` + runtime state on process start.
- **Sniffer observations**: per-tab media lists; cleared with the tab, never persisted (FR-420).
- **Blocker matcher**: compiled filter-list matcher (loaded from the shipped list file); reloaded on list update.
- **Parser output**: `ExtractResult` / parsed manifests live in memory; only the chosen variant + segment list are persisted (into `playlist_segments` at enqueue).
- **Remux temp files**: one temp file per playlist download (the mux output before publish); deleted after publish or on failure-with-fallback.
- **Refresh session**: one bounded session per expiry (4.4, FR-424–FR-426); in-memory only, ended by match / mismatch-restart / cancel / tab close.

## 4. Pipeline order (playlist download)

```
sniffer/extractor → ExtractResult (variants, segments)
  → picker (user picks variant; live → record-until-stop or reject)
  → enqueue (transferKind=PLAYLIST, playlist_segments rows written)
  → probe/plan (segment list is the plan; no byte-range planner)
  → workers × hlsParallelSegments (segment fetch → temp file per segment)
  → all DONE → remux (MediaExtractor → MediaMuxer → .part-shaped output;
                      fallback: original container + reason)
  → publishStep (single-pass verify+publish, 2.7 — unchanged)
  → COMPLETED (publishedUri, actualHash)
```

The remux step sits between segment completion and `publishStep`; it never replaces `publishStep`, and the publish preflight (~3×) accounts for it (FR-524/FR-531).
