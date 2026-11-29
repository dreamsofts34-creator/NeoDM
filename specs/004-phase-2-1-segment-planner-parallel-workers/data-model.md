# Phase 2.1 — Data Model

**Feature**: `004-phase-2-1-segment-planner-parallel-workers` | **Date**: 2026-11-26
**Spec**: `spec.md` | **Plan**: `plan.md` | **Research**: `research.md`

## Decision: Room v1 reused as-is — no migration

No table changes, no new columns, no migration (FR-033, research
Decisions 9–10). The Phase 1 schema already carries everything 2.1
needs; the table below states how each existing field is used now that
a download has N segments instead of one.

## Entities (existing, usage changes only)

### `downloads` (unchanged schema)

| Field | 2.1 usage |
|---|---|
| `totalBytes` | Planner input. `null` (unknown/chunked) ⇒ STREAM fallback, no segment table is planned. |
| `transferKind` | **Now meaningful**: `RANGE` = planned parallel download (N ≥ 2 segment rows); `STREAM` = single-stream fallback (no-range, unknown length, `< 2 MiB`, or effective connections == 1 — `plan()` returns `emptyList()`, never a 1-segment table). Set at enqueue/plan time; recorded, not silent. |
| `downloadedBytes` | **Sum of all segments' `downloadedBytes`** (research Decision 7). Maintained only by `checkpointSegments` inside one Room transaction. Never written from a single segment's value. |
| `etag` / `etagWeak` / `lastModified` | Validators, unchanged. Resume re-probe compares them once per download (FR-026); workers send `If-Range` per segment (FR-012). |
| `retryCount` | Max attempts across segments in the current failure episode (diagnostics). Per-segment counters live in memory on the segment handle (research Decision 11). |
| `errorReason` | Machine-readable code only, as Phase 1. New codes in 2.1: none required — `FILE_CHANGED`, `OFFSET_REJECTED`, and the existing taxonomy cover the new paths. A failed handshake on the h2-only server surfaces the existing TLS error reason. |
| `status` | Unchanged state machine. RUNNING now means "supervisor + ≥1 segment worker alive"; PAUSED means "all segments checkpointed". |

### `segments` (unchanged schema — the single source of truth, FR-004)

| Field | 2.1 usage |
|---|---|
| `downloadId` | FK to `downloads`, cascade delete (unchanged). |
| `segmentIndex` | `0..N-1` in plan order. Unique per download (enforced by construction in the planner + a uniqueness check in the simulation tests, not a DB constraint — no migration). |
| `startByte` | Inclusive start of the range. `segmentIndex * base` for all but the last segment. |
| `endByte` | Inclusive end — the last byte of the segment, stored as `endByte = endByteExclusive - 1` (Phase 1 convention, unchanged: the field holds the last byte INCLUSIVE per the existing KDoc — **implement team note**: Phase 1 stores `totalBytes - 1` with `null` for unknown length; 2.1 keeps that exact convention, so existing readers need no change). The last segment stores `totalBytes - 1` (its exclusive end is `totalBytes`); a ranged request therefore uses `Range: bytes=<start>-<endByte>` with no further `-1` — applying `-1` to the stored inclusive value would request one byte short. |
| `downloadedBytes` | Per-segment durable progress, committed only after fsync (FR-021). `0 <= downloadedBytes <= (endByte - startByte + 1)`. |
| `state` | `PENDING` → `RUNNING` → `DONE` / `FAILED` per segment. A segment is `DONE` when `downloadedBytes` equals its length. The download is complete only when **all** segments are `DONE`. |

### `EngineSettings` (new, DataStore — not Room)

| Key | Type | Default | Notes |
|---|---|---|---|
| `many_connections` | Boolean | `false` | Preferences DataStore file `neodm_settings`. The "many connections" advanced toggle (FR-020). Read as `Flow<Boolean>`, written via suspend `edit()`. Survives restarts. No user-facing UI in this phase (Phase 3.6); debug trigger is the only writer. |

## Invariants (enforced by construction + tests, not by DB constraints)

1. **Coverage**: for a `RANGE` download, its segments are contiguous,
   non-overlapping, and cover `[0, totalBytes)` exactly once.
   (`SegmentPlanner.validate` — research Decision 1; asserted by the
   randomized simulation tests after every step.)
2. **One writer per byte**: a worker writes only inside its own
   segment's `[startByte, endByte]`; the supervisor never assigns the
   same segment to two workers at once (per-segment handle map +
   `putIfAbsent`, research Decision 5).
3. **Durability ordering**: segment bytes → `FileChannel.force(false)`
   → only then `segments.downloadedBytes` commit (FR-021). The reverse
   order never occurs for any segment.
4. **Total = sum**: `downloads.downloadedBytes` always equals the sum of
   its segments' `downloadedBytes` (single transaction, research
   Decision 7).
5. **No second source of truth**: no sidecar file holds segment state
   (FR-004). The `.part` file holds bytes only; trust on recovery is
   `min(segment.downloadedBytes, max(0, file.length() - startByte))`
   per segment (research Decision 13).

## State transitions (per segment; download-level machine unchanged)

```
PENDING --(worker assigned)--> RUNNING --(segment complete)--> DONE
   |                              |  (retryable failure / stall)
   |                              +--> PENDING (re-queued from durable offset)
   |                              |  (never-retry failure)
   +--(cancel)--> (row deleted with download, CASCADE)
RUNNING --(pause)--> PENDING (durable offset checkpointed first)
DONE --(validator mismatch on resume re-probe)--> PENDING, downloadedBytes=0
        (whole download restarts from zero; never splice)
```

Download-level completion gate: `COMPLETED` requires all segments
`DONE` **and** the unchanged single-pass verify+publish (FR-027).
A download with any segment `FAILED` after its episode budget follows
the existing `ERROR → RETRY_WAIT → RUNNING` / `FAILED` path at the
download level; healthy segments are not restarted.
