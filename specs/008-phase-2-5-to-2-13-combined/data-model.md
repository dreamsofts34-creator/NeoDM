# Data Model: Phase 2.5–2.13 Combined — Full Engine

**Feature**: `008-phase-2-5-to-2-13-combined` | **Date**: 2026-11-27
**Spec**: `spec.md` | **Plan**: `plan.md` | **Research**: `research.md`

One Room migration (v2 → v3) carrying all row changes for the nine micro-phases, two new tables, one file-based journal snapshot, and the in-memory structures. Everything else reuses the Phase 1–2.4 model unchanged (`downloads`, `segments`, `DownloadStatus`, `SegmentState`, `queueRetryCount` from 2.4).

## 1. Persisted change: schema v2 → v3 (one migration)

### 1.1 `downloads` new columns

| Column | Type | Default | Rule |
|---|---|---|---|
| `speedLimitBytesPerSec` | `INTEGER` (nullable `Long?`) | `NULL` | Per-download cap, bytes/sec (2.5, FR-506). NULL = no per-download cap. Values < 1024 clamp to 1024 (FR-507); 0 is stored as NULL (unlimited). |
| `proxyHost` | `TEXT` (nullable) | `NULL` | Per-download proxy override host (2.10, FR-1003). NULL = use the global proxy. |
| `proxyPort` | `INTEGER` (nullable) | `NULL` | Per-download proxy override port. NULL = use the global proxy. Must be set together with `proxyHost` (both NULL or both set — enforced at write time). |
| `proxyCredentialRef` | `TEXT` (nullable) | `NULL` | Opaque credential reference for the per-download proxy (2.10, FR-1004). Never a credential value. |
| `ftpCredentialRef` | `TEXT` (nullable) | `NULL` | Opaque credential reference for FTP/FTPS auth (2.9, FR-906). Never a credential value. |
| `wifiOnly` | `INTEGER NOT NULL` | `0` | Per-download Wi-Fi-only flag (2.11, FR-1103). 1 = Wi-Fi only. Evaluation is row OR global: either flag set means Wi-Fi only. |
| `allowMetered` | `INTEGER` (nullable) | `NULL` | Per-download metered permission (2.11, FR-1104). NULL = inherit the global rule; 0 = wait on metered networks; 1 = allow metered networks. Nullable on purpose: a NOT NULL DEFAULT 1 column would make the flag always "set" and the global rule unreachable — the "only where set" rule in FR-1104 requires NULL to mean "not set". |

- Entity: `DownloadEntity` gains the seven fields above with Kotlin defaults matching the column defaults.
- Migration `Migration(2, 3)`: one `ALTER TABLE downloads ADD COLUMN …` per column (seven statements) + `CREATE TABLE host_history …`, registered in `DataModule.provideDatabase` via `.addMigrations(...)`. Database version becomes 3; the regenerated schema JSON is committed under `core-data/schemas/` — including the missing v2 JSON (a 2.4 close-out gap, regenerated here, not a new design). No destructive fallback. (Gate correction 2026-11-27: the migration does NOT `CREATE TABLE heal_log` — that table already exists since schema v1; see §1.3.)
- Existing columns reused unchanged: `retryCount`, `queueRetryCount` (2.4), `nextRetryAt`, `errorReason`, `expectedHash`, `actualHash`, `transport` (`Transport.HTTP` / `Transport.FTP` / `Transport.FTPS` — the enum gains FTP/FTPS values; HTTP stays the default), `transferKind`, `status`, `publishState`, `publishedUri`, `referrer`, `fileName`, `totalBytes`, `etag`.

### 1.2 New table: `host_history` (2.6, FR-601)

| Column | Type | Rule |
|---|---|---|
| `host` | `TEXT PRIMARY KEY` | Lower-cased URL host. One row per host. |
| `learnedConnectionLimit` | `INTEGER NOT NULL` | Current learned limit. Starts at the tier default (LOW 4, MID/HIGH 8); −1 on evidence (floor 1); +1 per completed download (ceiling = tier max, or 128 with many-connections on). |
| `avgThroughput` | `REAL NOT NULL` | EWMA bytes/sec over completed downloads (newest sample 25%). Unthrottled segments only (FR-605). 0 until the first unthrottled completion. |
| `lastOutcome` | `TEXT NOT NULL` | `SUCCESS` / `LIMITED` / `FAILED` — the last event that touched the row (diagnostics + 6.1 input). |
| `updatedAt` | `INTEGER NOT NULL` | Epoch ms of the last write. |

- Exactly one host-history table exists. Phase 6.1 reads it and adds no table (G-22).

### 1.3 Existing table: `heal_log` (since schema v1; 2.12 owns the ring buffer, FR-1208)

Gate correction 2026-11-27: this table is NOT new in 2.12 — it exists since schema v1, so no migration creates it. `action`/`outcome` are nullable in `HealLogEntity` (the write API permits null for observation-only rows); 2.12 writers always pass non-null values.

| Column | Type | Rule |
|---|---|---|
| `id` | `INTEGER PRIMARY KEY AUTOINCREMENT` | Row id. |
| `ts` | `INTEGER NOT NULL` | Epoch ms of the heal event. |
| `module` | `TEXT NOT NULL` | Module id from `ModuleDescriptor` (`core-engine`, `core-network`, …). |
| `event` | `TEXT NOT NULL` | What failed (`STALL`, `DB_CORRUPT`, `PART_MISSING`, `DISK_FULL`, `MODULE_START_FAILED`, …). |
| `action` | `TEXT` (nullable) | What was tried (`RECYCLE_CONNECTION`, `REDUCE_CONNECTIONS`, `LINK_REFRESH`, `MIRROR_SKIPPED`, `DB_REBUILD`, `SAFE_MODE_ENTER`, …). |
| `outcome` | `TEXT` (nullable) | `RECOVERED` / `FAILED` / `SKIPPED` / `ESCALATED` + a short detail. Never contains a URL, a credential, a token, or a cookie (redacted at write time). |

- Ring buffer: capped at 500 rows (oldest deleted on insert past the cap). The Self-heal activity screen reads it newest-first; diagnostics export reads it with the same redaction.

### 1.4 Journal snapshot (2.12, file — NOT a table)

- Location: app-private files dir, `journal_snapshot.json`, written atomically (temp file + rename).
- Content (active downloads only): download id, URL, `finalUrl`, validators (file name, total size, ETag), durable offsets per segment, segment table, status. Written on every state change of an active download and at most every 5 minutes (adopted throttle — the snapshot is a rebuild source, not a live log).
- Format: JSON via `kotlinx.serialization` (no reflection-based JSON). No credentials, no tokens, no cookies in the file.
- Purpose: rebuild a corrupt database (FR-1205). It is never read while Room is healthy.

### 1.5 `EngineSettings` new keys (DataStore, `:core-data`)

| Key | Type | Default | Rule |
|---|---|---|---|
| `global_speed_limit_bps` | `Long?` | `null` (unlimited) | Global cap, bytes/sec (2.5, FR-506). < 1024 clamps to 1024; 0 stored as null. |
| `full_speed_when_away` | `Boolean` | `false` | Bypass both buckets when presence is away (2.5, FR-512). |
| `proxy_host` / `proxy_port` / `proxy_credential_ref` | `String?` / `Int?` / `String?` | `null` | Global proxy (2.10, FR-1003). Credential is a reference, never a value. |
| `wifi_only_global` | `Boolean` | `false` | Global Wi-Fi-only rule (2.11, FR-1103). |
| `allow_metered_global` | `Boolean` | `true` | Global metered permission (2.11, FR-1104). |

- All keys are read by the engine as `Flow`s; the engine reacts to changes live (no restart). Only the UI (Phase 3) writes them; the engine never writes settings.

### 1.6 Row states touched by this spec

| Field | Throttled | `WAITING_NETWORK` | `VERIFYING` / `PUBLISHING` | FTP download |
|---|---|---|---|---|
| `status` | `RUNNING` (unchanged — throttling is not a state) | `WAITING_NETWORK` | `VERIFYING` → `PUBLISHING` → `COMPLETED` | `RUNNING` (unchanged — transport is not a state) |
| `speedLimitBytesPerSec` | the enforced per-download cap | unchanged | unchanged | unchanged |
| `errorReason` | unchanged | `WIFI_ONLY` / `METERED_NOT_ALLOWED` / `CAPTIVE_PORTAL` / null (plain loss) | `HASH_MISMATCH` / `SIZE_MISMATCH` on failure, else null | `FTP_AUTH_FAILED` / `FTP_REST_UNSUPPORTED` on failure |
| `transport` | unchanged | unchanged | unchanged | `FTP` / `FTPS` |
| `actualHash` | unchanged | unchanged | SHA-256 computed, persisted on success | unchanged |
| `updatedAt` | on every write | on every write | on every write | on every write |

## 2. In-memory structures (never persisted)

### 2.1 `TokenBucket` (new, `:core-network`, 2.5)

| Field | Type | Rule |
|---|---|---|
| `rateBytesPerSec` | `AtomicLong` (volatile read) | Current cap; swapped live on a settings/row change. 0 = unlimited (bucket bypassed, not consulted). |
| `capacityBytes` | `Long` | max(rate, 32 KiB), recomputed on a rate change; existing tokens are kept, never reset, on a change. |
| `tokens` | `Double` (guarded by the bucket lock) | Fractional balance; refilled from `System.nanoTime` on every acquire. |
| `waitQueue` | FIFO queue of waiters | First-in-first-out (FR-505); a waiter is woken when tokens cover its chunk or the rate changes. |

### 2.2 `SpeedLimiter` (new, `:core-network`, 2.5)

| Field | Type | Rule |
|---|---|---|
| `globalBucket` | `TokenBucket` | Single, shared by all HTTP downloads. |
| `perDownloadBuckets` | `ConcurrentHashMap<Long, TokenBucket>` | Keyed by download id; created on first throttled read, pruned when the download leaves RUNNING (terminal, pause, cancel). |
| `presence` | `StateFlow<Boolean>` (from `PresenceProvider`) | Read per acquire (volatile read, no allocation). Away + toggle on → both buckets bypassed. |

### 2.3 `ThrottledSource` (new, `:core-network`, 2.5)

A `ForwardingSource` wrapping `res.body.source()`. Per `read()`: delegate the read, then acquire tokens for the bytes returned (post-acquire), parking in ≤100 ms slices while updating the segment handle's `throttleWaitAtMs` each slice and checking pause/cancel. Closes with the delegate. No allocation per read.

### 2.4 Attempt activity (existing handles, one new field, 2.5)

| Field | Where | Rule |
|---|---|---|
| `throttleWaitAtMs` | `SegmentHandle` / `WorkerHandle` (new, `@Volatile var`) | Advanced by `ThrottledSource` on every wait slice. The watchdog's liveness input is max(`lastByteAtMs`, `throttleWaitAtMs`) (FR-510). |
| `lastByteAtMs` | existing on both handles | Unchanged: set at attempt start, advanced on every chunk read. |

### 2.5 `HostWaitRegistry` (existing, `:core-engine`, 2.4 — reused, not duplicated)

Per-host `Retry-After` not-before map. 2.5–2.13 add no second host map; the learned limit (2.6) and the not-before wait (2.4) are different facts and stay in different structures.

### 2.6 Supervisor state (new, `:core-runtime`, 2.12)

| Field | Type | Rule |
|---|---|---|
| `failuresByModule` | `ConcurrentHashMap<String, ArrayDeque<Long>>` | Failure timestamps per module; pruned to the 10-minute window on every insert. |
| `breakerState` | `ConcurrentHashMap<String, BreakerState>` | `CLOSED` / `OPEN(untilMs)` / `HALF_OPEN` per module. OPEN at ≥3 failures in 10 min; HALF-OPEN after the 10-minute cooldown for one try. In-memory only — a restart re-evaluates from the marker file + HealLog. |
| `restartBackoffMs` | per-module | Exponential backoff + jitter per restart attempt (starting 1 s, doubling, cap 60 s — the 2.4 numbers, reused). |

### 2.7 `PresenceProvider` (new, `:core-runtime`, 2.5)

```kotlin
interface PresenceProvider {
    /** True when the user is present: screen ON and the app in the foreground. */
    val isPresent: StateFlow<Boolean>
}
```

Implemented in `:app` (`AppPresenceProvider`: screen broadcast + process lifecycle). Test fake in `EngineTestKit`. When no provider is registered, presence defaults to present.

### 2.8 `CredentialRef` (new, `:core-runtime`, 2.9/2.10)

```kotlin
@JvmInline
value class CredentialRef(val alias: String)
```

An opaque Keystore alias reference. The resolving interface:

```kotlin
interface CredentialStore {
    /** Returns the credential value for the alias, or null when absent. Never logs the value. */
    suspend fun resolve(ref: CredentialRef): CharArray?
}
```

Production implementation is Phase 3.6 (Keystore + Tink). The harness uses an in-memory test provider behind the same interface. No credential value is ever stored in Room, logged, or placed in an error string.

### 2.9 `Transport` (new, `:core-engine`, 2.9)

```kotlin
interface Transport {
    /** Opens one ranged connection for a segment: returns the response source for [range]. */
    fun openRange(url: String, range: LongRange, credential: CredentialRef?): TransportConnection
    /** Opens a single-stream connection (unknown length, REST-unsupported FTP). */
    fun openStream(url: String, credential: CredentialRef?): TransportConnection
    /** Whether this transport supports ranged resume for the given URL. */
    fun supportsRange(url: String): Boolean
}
```

`HttpTransport` (existing HTTP path moved behind the interface) and `FtpTransport` / `FtpsTransport` (Commons Net) implement it. The planner, workers, retry, checkpoint, and recovery code call the interface and never branch on transport.

## 3. Events

No new `DownloadEvent` variants are added by this spec except where noted. Existing events carry the new behaviour:

| Event | Payload (existing) | New use |
|---|---|---|
| `DownloadEvent.Progress` | `downloaded, total, bps, segmentCount, segmentRanges` | `bps` reflects the throttled rate (2.5); the progress tick follows the tier (2.13). |
| `DownloadEvent.StateChanged` | status | Carries `WAITING_NETWORK`, `VERIFYING`, `PUBLISHING` entries/exits (2.7, 2.11). |
| `DownloadEvent.Completed` | `publishedUri, actualHash` | `actualHash` is the persisted SHA-256 (2.7). |
| `HostLimitEvidence` (2.4) | `host, signal, timestampMs` | 2.6's only evidence input (FR-603) — the table is written from this event, never from anything else. |

Heal events are written to the `heal_log` table (FR-1208), not to the event channel — the channel is for download state, the HealLog is for healing. The Self-heal activity screen reads the table.

## 4. State transitions added by this spec

```
RUNNING → WAITING_NETWORK → RUNNING     (2.11: loss / disallowance / portal → resume; reason on the row)
WAITING_NETWORK → PAUSED                (2.11: user pause wins over the wait)
RUNNING → VERIFYING → PUBLISHING → COMPLETED   (2.7: already in the table; this spec proves it)
VERIFYING → FAILED                      (2.7: HASH_MISMATCH / SIZE_MISMATCH, pending entry deleted)
RUNNING → PAUSED                        (2.12: Safe Mode entry checkpoints and pauses running downloads)
```

`WAITING_NETWORK` already allows `{RUNNING, PAUSED, CANCELLED, FAILED}` and `VERIFYING` already allows `{PUBLISHING, FAILED, CANCELLED}` — no transition-table change is expected; the implement team verifies it and records the verification in the combined gate. `WAITING_LIMIT` stays dormant (data cap has no owning phase). `REFRESHING_LINK` behaviour is unchanged from 2.4.

## 5. Recovery additions

- `Recovery.reconcile()` gains `WAITING_NETWORK` rows: clamp segments to trusted offsets (as for PAUSED / RETRY_WAIT), status untouched (FR-1108).
- The Doctor (2.12) runs at startup: `quick_check` → invariants → DB↔`.part`↔MediaStore reconcile (including orphan `IS_PENDING` resolution per FR-705) → stuck-state repair → journal-snapshot rebuild when the database is corrupt (FR-1205). A `PUBLISHING` row found at startup with a recorded pending entry is resolved exactly once (republish if the `.part` is intact, delete if not).
- Boot (2.8) re-schedules WorkManager and posts a resume notification; it never starts a download (FR-807). Recovery never auto-starts (FR-808).
