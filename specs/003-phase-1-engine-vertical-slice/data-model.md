# Phase 1 — Data Model

**Feature**: `003-phase-1-engine-vertical-slice` | **Date**: 2026-11-26
**Spec**: `spec.md` | **Research**: `research.md` (Decisions 13–14)
**Room schema version**: **1** (first real schema; no migration — Phase 0
shipped no tables). `exportSchema = true`, schema JSON committed under
`core-data/schemas/`.

## Entities

### `downloads` (one row per file to fetch)

| Column | Type | Notes |
|---|---|---|
| `id` | `Long` PK, autoGenerate | Stable identity; never reused |
| `url` | `String` (not null) | Original URL as given (before redirects) |
| `finalUrl` | `String?` | URL after the probe's redirect trail; null until probed |
| `referrer` | `String?` | Null in Phase 1 (no browser yet) |
| `cookieRef` | `String?` | Null in Phase 1 (no secrets yet; Keystore+Tink ref from Phase 3.6) |
| `userAgent` | `String?` | Null in Phase 1 (default OkHttp UA) |
| `fileName` | `String` (not null) | Sanitized (research Decision 6); final name written back after publish |
| `mimeType` | `String?` | From probe `Content-Type` (trap flag if `text/html`) |
| `totalBytes` | `Long?` | Null = unknown / chunked (FR-002). 64-bit, no 32-bit truncation (FR-009) |
| `etag` | `String?` | Strong ETag only (no `W/` prefix). Null = none |
| `etagWeak` | `String?` | Weak ETag as received, diagnostics only; never a resume validator |
| `lastModified` | `String?` | Raw `Last-Modified` header value (HTTP-date string) |
| `transferKind` | `String` | `RANGE` / `STREAM` in Phase 1 (`PLAYLIST` / `TORRENT` exist in the enum for later phases, never written here) |
| `transport` | `String` | `HTTP` in Phase 1 |
| `status` | `String` | See state machine below |
| `priority` | `Int` | Default 0; queue ordering is Phase 3 — stored now, unused now |
| `categoryId` | `Long?` | Null in Phase 1 (categories are Phase 3.2) |
| `queueId` | `Long?` | Null in Phase 1 (queues are Phase 3.4) |
| `destination` | `String?` | Null = default `Download/`; SAF tree ref is a later phase |
| `partPath` | `String` (not null) | Absolute path of the app-private `.part` file |
| `publishedUri` | `String?` | MediaStore `Uri` string once an entry is created (PENDING_ENTRY onwards) |
| `publishState` | `String` | `NONE` / `PENDING_ENTRY` / `DONE` (FR-011, FR-020) |
| `expectedHash` | `String?` | 64-char lowercase hex SHA-256 when supplied (FR-038); validated on write, never MD5/SHA-1 |
| `actualHash` | `String?` | SHA-256 computed during the verify+publish pass |
| `errorReason` | `String?` | Machine-readable reason code, e.g. `NOT_FOUND`, `FILE_CHANGED`, `OUT_OF_SPACE`, `HASH_MISMATCH`, `TOO_MANY_REDIRECTS`, `TLS_ERROR`, `LINK_EXPIRED`, `OFFSET_REJECTED`, `RESUME_UNSAFE_NO_VALIDATOR` — plus a human-readable `errorDetail`? No: one column holds the code; the user-facing string is formatted from the code at display time (no free-text error blobs in the DB) |
| `retryCount` | `Int` | Attempts used in the current failure episode; reset on success |
| `nextRetryAt` | `Long?` | Epoch ms of the next permitted retry (Retry-After / backoff); null when not waiting |
| `downloadedBytes` | `Long` | **Committed only after fsync** (FR-035). Live progress is in-memory only |
| `sourceType` | `String` | `DIRECT` in Phase 1 (`BROWSER` / `EXTRACTOR` / `REMOTE` / `MCP` later) |
| `createdAt` / `updatedAt` | `Long` | Epoch ms |

Indices: `status` (queue/dispatcher queries later), `createdAt`.
Validation on write: `totalBytes >= 0` when non-null; `expectedHash`
matches `^[0-9a-f]{64}$` when non-null; `fileName` is non-empty and
contains no `/` or `\` (defence in depth — the sanitizer already
guarantees this); `downloadedBytes <= totalBytes` when `totalBytes`
is known (a violation means the `.part` is corrupt → Doctor input).

### `segments` (one row per byte range; exactly **one** row in Phase 1)

| Column | Type | Notes |
|---|---|---|
| `id` | `Long` PK, autoGenerate | |
| `downloadId` | `Long` FK → `downloads.id`, `CASCADE` delete | Index on `downloadId` |
| `segmentIndex` | `Int` | `0` in Phase 1 (single segment covers the whole file) |
| `startByte` | `Long` | `0` in Phase 1 |
| `endByte` | `Long?` | `totalBytes - 1` when known, null for unknown length |
| `downloadedBytes` | `Long` | Committed only after fsync (FR-035); the segment's durable offset |
| `state` | `String` | `PENDING` / `RUNNING` / `DONE` / `FAILED` (segment-level; Phase 2 adds splitting) |

The single-segment row exists from day one so Phase 2's planner adds
rows instead of migrating the table. Invariant: for a Phase 1 download
there is exactly one segment; `segments.downloadedBytes` and
`downloads.downloadedBytes` are committed in the **same** Room
transaction (one batched write per checkpoint, FR-036).

### `heal_log` (ring buffer, `:core-runtime`)

| Column | Type | Notes |
|---|---|---|
| `id` | `Long` PK, autoGenerate | |
| `ts` | `Long` | Epoch ms |
| `module` | `String` | e.g. `core-engine` |
| `event` | `String` | e.g. `PART_OPEN_FAILED`, `HEALTH_FAILED` |
| `action` | `String?` | What was observed/done — Phase 1: observation only, e.g. `REPORTED` |
| `outcome` | `String?` | e.g. `APP_ALIVE` |

Bounded: the DAO deletes rows beyond the newest 500 on insert
(ring buffer; architecture.md §13.6). No URLs, tokens or cookies in
any column — redaction is a write-path rule, not a hope.

### Tables deliberately **not** created in Phase 1

`categories`, `queues`, `host_history`, `hash_index`,
`paired_devices`, `site_rules`, `playlist_segments`,
`journal_snapshot` (architecture.md §3) — all Phase 2+. The schema
is written so adding them is additive, never a rewrite. `Doctor`
recovery in Phase 2.12 reads `downloads` + `segments` + the
`publishState`/`publishedUri` columns defined here.

## Non-persisted value objects (in-memory / API, not Room)

### `ProbeResult` (returned by `ProbeClient`, fields copied onto `downloads`)

| Field | Type | Notes |
|---|---|---|
| `finalUrl` | `String` | After redirects |
| `redirectTrail` | `List<RedirectHop{url, status}>` | Hop list for diagnostics (research Decision 2) |
| `totalBytes` | `Long?` | From `Content-Range`, null = unknown |
| `rangeSupported` | `Boolean` | True only on 206 + valid `Content-Range` |
| `etag` / `etagWeak` / `lastModified` | `String?` | As stored on `downloads` |
| `fileName` | `String` | Sanitized |
| `mimeType` | `String?` | |
| `isTrap` | `Boolean` | True when `Content-Type: text/html` and a file was expected (FR-008) |
| `failureReason` | `String?` | e.g. `TOO_MANY_REDIRECTS`, `TLS_ERROR` — probe-level failure, no download row is created |

### `ModuleDescriptor` / `HealthReport` (`:core-runtime`, architecture §13.1)

- `ModuleDescriptor`: `id: String`, `dependsOn: List<String>`,
  `safeModeEligible: Boolean` (engine = true),
  `recoveryPolicy: RecoveryPolicy(maxRestarts, backoffMs,
  breakerThreshold)` — policy is *declared* in Phase 1, *enforced* by
  the Supervisor in Phase 2.12.
- `HealthReport`: `moduleId`, `health: OK | DEGRADED | FAILED`,
  `reason: String?`, `reportedAt: Long`. Carried on the `HealthBus`
  (`StateFlow<Map<String, HealthReport>>`).

### `DeviceProfile` (`:core-runtime`, architecture §14.1)

- `tier: LOW | MID | HIGH` from `isLowRamDevice()`, `memoryClass`,
  total RAM, CPU cores (tier thresholds are Phase 2.13's calibration;
  Phase 1 only needs the tier to exist and to select the checkpoint
  interval: LOW 3 s / MID 2 s / HIGH 1–2 s).
- Live signals (memory pressure, thermal, battery saver) are observed
  inputs in later phases; Phase 1 stores the tier only.

## State machine

States (all in the enum from day one; **dormant** ones are marked —
the engine never enters them in Phase 1, per the spec clarification):

```
QUEUED → PROBING → RUNNING ⇄ PAUSED
RUNNING → ERROR → RETRY_WAIT → RUNNING
RUNNING → VERIFYING → PUBLISHING → COMPLETED
RUNNING → WAITING_NETWORK → RUNNING        (dormant in Phase 1)
RUNNING → WAITING_LIMIT → RUNNING          (dormant in Phase 1)
RUNNING → REFRESHING_LINK → RUNNING        (dormant in Phase 1)
any state → FAILED / CANCELLED
```

Transition table (allowed `from → to`; anything else is rejected and
is a bug — the transition function is pure Kotlin and unit-tested,
including a test that asserts every invalid pair is rejected):

| From | To |
|---|---|
| QUEUED | PROBING, CANCELLED, FAILED |
| PROBING | RUNNING, FAILED, CANCELLED (probe failure → FAILED with reason; probe trap → FAILED `HTML_TRAP`) |
| RUNNING | PAUSED, ERROR, VERIFYING, WAITING_NETWORK*, WAITING_LIMIT*, REFRESHING_LINK*, FAILED, CANCELLED |
| PAUSED | RUNNING (resume), CANCELLED, FAILED |
| ERROR | RETRY_WAIT, FAILED |
| RETRY_WAIT | RUNNING, PAUSED, CANCELLED, FAILED |
| VERIFYING | PUBLISHING, FAILED, CANCELLED |
| PUBLISHING | COMPLETED, FAILED, CANCELLED |
| WAITING_NETWORK* | RUNNING, PAUSED, CANCELLED, FAILED |
| WAITING_LIMIT* | RUNNING, PAUSED, CANCELLED, FAILED |
| REFRESHING_LINK* | RUNNING, FAILED, CANCELLED |
| COMPLETED | — (terminal) |
| FAILED | — (terminal for that row; a manual retry is a fresh `enqueue` creating a **new** row — never a same-row re-enqueue. `resume` on FAILED is a no-op.) |
| CANCELLED | — (terminal) |

\* Dormant in Phase 1: rows exist in the table so later phases need
no migration, but no Phase 1 code path produces them — a dropped
connection goes `RUNNING → ERROR → RETRY_WAIT → RUNNING`, never to
`WAITING_NETWORK` (network callbacks are Phase 2.11). A test asserts
that the engine's Phase 1 transition call-sites never target a
dormant state.

Rules:
- Every status change is a Room transaction that also updates
  `updatedAt`; `downloadedBytes` changes only ride with a checkpoint
  transaction (FR-036).
- There is deliberately **no** PROBING → PAUSED row: pausing a
  download that is not RUNNING is a no-op (spec FR-013) — the probe
  finishes first, then RUNNING → PAUSED applies.
- `FAILED` always carries `errorReason`; `COMPLETED` always carries
  `actualHash` + `publishedUri` + `publishState = DONE`.
- Crash recovery (app start): rows in `RUNNING` are re-read from Room
  and treated as **PAUSED** until the `.part` + validators are checked
  (a `RUNNING` row with no live worker is a crash leftover, not a
  running download); rows in `VERIFYING`/`PUBLISHING` go through the
  publish-recovery rule (research Decision 11); rows in `RETRY_WAIT`
  keep `nextRetryAt` and resume waiting.
- `.part` trust rule on recovery: trusted bytes =
  `min(file.length(), downloadedBytes)`; if the file is shorter than
  the committed offset, the offset is clamped down to the file length
  and the difference is re-downloaded (spec edge case).

## Relationships

```
downloads 1 ── 1..n segments        (exactly 1 in Phase 1)
downloads 1 ── 0..n heal_log        (by module + time, not FK — the log is a ring buffer)
ProbeResult ──► downloads           (copied onto the row at enqueue/probe time; no separate table)
ModuleDescriptor ──► HealthReport   (in-memory via HealthBus; HealLog persists the event)
```
