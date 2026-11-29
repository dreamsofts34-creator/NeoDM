# Data Model: Phase 2.4 — Retry + Backoff + Link Expiry

**Feature**: `007-phase-2-4-retry-backoff-link-expiry` | **Date**: 2026-11-27
**Spec**: `spec.md` | **Plan**: `plan.md` | **Research**: `research.md`

One persisted change, three in-memory structures, one contract value type,
and five new events. Everything else reuses the Phase 1–2.3 model
unchanged (`downloads`, `segments`, `DownloadStatus`,
`SegmentState`).

## 1. Persisted change: `downloads.queueRetryCount` (schema v1 → v2)

| Column | Type | Default | Rule |
|---|---|---|---|
| `queueRetryCount` | `INTEGER NOT NULL` | `0` | Queue-level re-tries used (FR-011/FR-014). Incremented when an exhausted episode re-queues the download; reset to 0 on success (COMPLETED) and on a manual retry (fresh `enqueue`). Counting rule: re-queue while count < 3; on an episode exhaustion with count == 3 the download goes FAILED — exactly 3 re-queues, FAILED on the 4th episode exhaustion. Never reset by a restart, a pause, or a re-split. |

- Entity: `DownloadEntity.queueRetryCount: Int = 0` with
  `@ColumnInfo(defaultValue = "0")`.
- Migration `Migration(1, 2)`:
  `ALTER TABLE downloads ADD COLUMN queueRetryCount INTEGER NOT NULL DEFAULT 0`,
  registered in `DataModule.provideDatabase` via `.addMigrations(...)`.
  Database version becomes 2; the regenerated schema JSON is committed
  under `core-data/schemas/`. No destructive fallback.
- Existing columns reused unchanged: `retryCount` (per-episode attempts,
  max across segments, reset on fresh episode / pause / manual retry —
  NOT on success: the episode's attempts stay on the row after success,
  pinned by `RetryHarnessTest` leg 1),
  `nextRetryAt` (epoch ms of the next permitted retry; also the
  queue-level re-try time), `errorReason` (machine-readable code only),
  `referrer`, `fileName`, `totalBytes`, `etag`, `etagWeak`,
  `lastModified`.
- **No other schema change.** Per-segment attempt counts stay
  in-memory (research Decision 13); the host not-before map is
  in-memory (research Decision 4); no host-history table is written
  in this phase (FR-005).

### Row states touched by this phase

| Field | RETRY_WAIT | REFRESHING_LINK | Queue-end re-queue |
|---|---|---|---|
| `status` | `RETRY_WAIT` | `REFRESHING_LINK` | `QUEUED` |
| `retryCount` | attempts used in the episode | unchanged (episode over) | reset to `0` (fresh episode) |
| `queueRetryCount` | unchanged | unchanged | `+1` |
| `nextRetryAt` | `now + waitMs` | `null` (no timeout while app alive) | `now + 30_000` |
| `errorReason` | failure reason code | `LINK_EXPIRED` | kept (recorded reason) |
| `updatedAt` | on every write | on every write | on every write |

## 2. In-memory structures (never persisted)

### 2.1 `HostWaitRegistry` (new, `:core-engine`)

Per-host `Retry-After` not-before map (FR-013).

| Field | Type | Rule |
|---|---|---|
| `notBeforeByHost` | `ConcurrentHashMap<String, Long>` | host (lower-cased URL host) → epoch ms before which no new request to that host may start. `record(host, waitMs)` stores `max(existing, now + waitMs)`; `waitUntil(host)` returns the value or null. Never persisted; a process death ends the wait (a server that still rate-limits answers 429 again). |

### 2.2 Per-run host-limit cap (new, supervisor-local in `EngineImpl`)

| Field | Type | Rule |
|---|---|---|
| `observedHostLimit` | `Int?` (per download run, in-memory) | Set when host-limit evidence is emitted: the count of live transferring workers at that moment. The supervisor launch gate becomes `liveWorkers >= min(plannedCap, observedHostLimit ?: plannedCap)`. Dies with the run; never persisted, never shared across downloads (research Decision 9; spec FR-005 explicitly adopts this cap as a 2.4 mechanism). |

### 2.3 Attempt activity (existing handles, one new field)

| Field | Where | Rule |
|---|---|---|
| `attemptBeganMs` | `SegmentHandle`, `WorkerHandle` (new, `@Volatile var`) | Set just before `call.execute()` for every attempt. A sibling counts as actively transferring iff `lastByteAtMs > attemptBeganMs` (research Decision 2). |
| `lastByteAtMs` | existing on both handles | Unchanged: set at attempt start, advanced on every chunk read. |
| `attempts` | `SegmentHandle` (existing) | Per-segment episode count, seeded from the row `retryCount` on worker start after a restart (research Decision 13). A split thief inherits the victim's count. |

## 3. Contract value type: `RefreshedLink` (new, `:core-engine`)

```kotlin
data class RefreshedLink(
    val url: String,
    /** File name observed for the fresh URL; null when the implementor could not observe one. */
    val fileName: String?,
    /** Total size observed for the fresh URL; null when unknown. */
    val totalBytes: Long?,
    /** Strong ETag observed for the fresh URL; null when none. */
    val etag: String?,
)
```

Validation rule (FR-009): every validator the implementor supplies
must equal the stored value (`fileName`, `totalBytes`, `etag`). A null
validator is "not observed", not "mismatched" — it is skipped, never
treated as a match or a mismatch. If any supplied validator differs,
the download restarts from zero with reason `REFRESHED_FILE_CHANGED`
and never splices. If all supplied validators match, the download
resumes from its durable offset with zero bytes re-downloaded. The
validator-safe resume rules (200-to-ranged discards the partial file;
416 handled, never a loop; no strong validator means resume is
unsafe) apply unchanged on the refreshed link.

## 4. `LinkRefresher` (changed, `:core-engine`)

```kotlin
interface LinkRefresher {
    /**
     * Returns a fresh URL plus the validators observed for it, or null
     * when refresh is impossible. May suspend while the user-assisted
     * flow runs (notification tap → referrer page → matching download);
     * the suspension MUST be cancellable (no swallowing of
     * CancellationException) so a user cancel ends the wait. The engine
     * calls this at most once per expiry; a failed refresh is never
     * retried by looping this call.
     */
    suspend fun refresh(download: DownloadEntity): RefreshedLink?
}
```

Replaces `refresh(downloadId: Long): String?`. No production
implementor ships in this phase; the contract is proven by a harness
test double. The browser (4.4) and extractor (5.5) implement it; no
second refresh path may be built.

## 5. Events (new `DownloadEvent` variants, `:core-engine`)

The download id rides on the existing flow pair, as today. Each event
is emitted at the moment the decision is taken, with the Room row
already updated (FR-014).

| Event | Payload | When |
|---|---|---|
| `RetryScheduled` | `reason: String, attempt: Int, nextRetryAtMs: Long` | A retryable failure schedules a retry (per segment). |
| `EpisodeExhausted` | `reason: String, queueRetryCount: Int` | An episode is exhausted (5 attempts) — before the re-queue or the FAILED transition. |
| `LinkExpired` | `referrer: String?, fileName: String, totalBytes: Long?, etag: String?` | The download enters `REFRESHING_LINK`. Also re-emitted once per engine start for each persisted `REFRESHING_LINK` row (notification re-post). |
| `LinkRefreshed` | `newUrl: String, resumedFromOffsetBytes: Long` | A refreshed link is accepted and the download resumes (or restarts from zero — then `resumedFromOffsetBytes = 0`). |
| `HostLimitEvidence` | `host: String, signal: String, timestampMs: Long` | A new connection fails with 403/429/RST while a sibling transfers. `signal` is `FORBIDDEN_403`, `RATE_LIMITED_429`, or `CONNECTION_RESET`. This is the evidence Phase 2.6 learns from — an event only, never a table. |

`StateChanged` continues to carry `RETRY_WAIT` / `REFRESHING_LINK` /
`QUEUED` / `RUNNING` / `FAILED` transitions as today.

## 6. State transitions added by this phase

```
RUNNING → RETRY_WAIT → RUNNING            (backoff; unchanged, now also per segment via RetryScheduled)
RUNNING → REFRESHING_LINK → RUNNING       (refreshed link resumes from durable offset)
RUNNING → REFRESHING_LINK → FAILED        (null refresher / no implementor / fresh URL 403 on first use; LINK_EXPIRED)
RUNNING → REFRESHING_LINK → CANCELLED     (user cancels while waiting)
RUNNING → QUEUED  (episode exhausted, queueRetryCount < 3; nextRetryAt = now + 30 s)
QUEUED  → RUNNING (delayed restart after nextRetryAt; or user resume, which bypasses the wait)
RUNNING → FAILED  (episode exhausted with queueRetryCount == 3; never-retry failure after awaitAll)
```

`DownloadStateMachine` already allows `RUNNING → REFRESHING_LINK`
and `REFRESHING_LINK → RUNNING / FAILED / CANCELLED`; `QUEUED →
RUNNING` is **not** in the table today (QUEUED allows only PROBING /
CANCELLED / FAILED) — the delayed restart must go
`QUEUED → PROBING → RUNNING` through the existing `runWorker` entry
path, exactly as a fresh download does. No transition-table change is
needed. `REFRESHING_LINK` leaves `dormantStates`.

## 7. Recovery additions

`Recovery.reconcile()` gains `REFRESHING_LINK` in its status list:
clamp segments to trusted offsets (as for PAUSED / RETRY_WAIT),
status untouched. `EngineImpl.ready` re-enters the refresh wait for
those rows (re-emit `LinkExpired` once, re-await the refresher).
`RETRY_WAIT` rows keep status + `nextRetryAt` (unchanged); on resume
the wait restarts from the stored `nextRetryAt`, the episode from the
seeded `retryCount` (Decision 13). A QUEUED row with a past
`nextRetryAt` (process died mid-wait) is startable by `resume()` or a
later engine start — it is not auto-started by recovery.
