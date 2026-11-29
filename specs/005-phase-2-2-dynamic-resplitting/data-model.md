# Phase 2.2 — Data Model

**Feature**: `005-phase-2-2-dynamic-resplitting` | **Date**: 2026-11-26
**Spec**: `spec.md` | **Plan**: `plan.md` | **Research**: `research.md`

## Decision: Room v1 reused as-is — no migration

No table changes, no new columns, no migration (research Decision 13).
The Phase 2.1 schema already carries everything 2.2 needs; the table
below states how each existing field is used now that a segment can be
split while it is running. The one new rule is the **fresh-index rule**
(research Decision 5): a stolen half is a new row with
`segmentIndex = max(existing indices) + 1`; existing rows are never
renumbered, because live worker handles are keyed by
`(downloadId, segmentIndex)`.

## Entities (existing, usage changes only)

### `downloads` (unchanged schema)

| Field | 2.2 usage |
|---|---|
| `totalBytes` | Unchanged. The split point is always computed inside `[0, totalBytes)`; the table still covers exactly this range after every split. |
| `transferKind` | Unchanged. `RANGE` downloads may re-split; `STREAM` downloads never do (FR-009) — `runSingleStream` is untouched. |
| `downloadedBytes` | Still the sum of all segments' `downloadedBytes`, maintained inside one Room transaction — now also by `splitSegment` (it recomputes the sum after shortening the victim and inserting the new row, in the same transaction). |
| `etag` / `etagWeak` / `lastModified` | Unchanged. A stolen half sends `If-Range` with the same stored validators as any other segment worker (it is an ordinary segment). |
| `retryCount` | Unchanged (max attempts across segments, diagnostics). A stolen half's attempts count from 0, like any new segment worker. |
| `status` | Unchanged state machine. RUNNING now means "supervisor + ≥1 segment worker alive, steals included". |

### `segments` (unchanged schema — the single source of truth, FR-007)

| Field | 2.2 usage |
|---|---|
| `downloadId` | FK to `downloads`, cascade delete (unchanged). |
| `segmentIndex` | **Fresh-index rule**: initial rows are `0..N-1` in plan order; each stolen half gets `max(existing indices) + 1`. Indices are unique per download (enforced by construction in `splitSegment`, checked in the simulation tests), but they are **no longer byte order** — any code that needs byte order sorts by `startByte`. |
| `startByte` | Inclusive start. For a stolen half: the split point. For a shortened victim: unchanged. |
| `endByte` | Inclusive end (Phase 1 convention, unchanged). For a shortened victim: `splitPoint - 1`. For a stolen half: the victim's old `endByte`. A ranged request still uses `Range: bytes=<start>-<stored endByte>` with no further `-1`. |
| `downloadedBytes` | Per-segment durable progress, committed only after fsync. Victim: unchanged by the split record (its durable value is ≤ the clip length — the victim checkpointed at the clip before reporting Split). Stolen half: `0`. |
| `state` | `PENDING` → `RUNNING` → `DONE` / `FAILED` per segment, unchanged. The victim's row becomes `DONE` in the split transaction iff its durable bytes equal its new (shortened) length, else it stays `RUNNING` until its worker... — no: the victim's worker has already returned Split, so a victim left `RUNNING` with durable bytes short of its new length can only happen if its final checkpoint did not land (DB error path) — in that case the supervisor relaunches a worker for the original segment (plan §Implementation, research Decision 6), which drives it to `DONE`. A stolen half starts `PENDING` and follows the normal lifecycle. |

### `EngineSettings` (unchanged, DataStore — not Room)

No change. Re-splitting has no toggle (spec Assumptions); the
`many_connections` toggle still bounds the cap that stealing must
respect. The test-only `resplittingEnabled` flag is a constructor
parameter on `EngineImpl`, not a setting — it is never persisted.

## The split operation (one Room transaction)

`DownloadRepository.splitSegment(downloadId, victimId, splitPoint,
newSegmentIndex, now)` — all inside one `db.withTransaction`:

```
1. victim = segments.getForDownload(downloadId).first { id == victimId }
2. if victim.state == DONE → abort, return null (no changes)
3. oldEnd = victim.endByte                      // inclusive
   newVictimLength = splitPoint - victim.startByte
   victim := victim.copy(
       endByte = splitPoint - 1,
       state = if (victim.downloadedBytes == newVictimLength) DONE else RUNNING)
   // downloadedBytes UNCHANGED — never claim bytes that are not fsynced
4. newRow = SegmentEntity(downloadId, segmentIndex = newSegmentIndex,
       startByte = splitPoint, endByte = oldEnd,
       downloadedBytes = 0, state = PENDING)
   newId = segments.insert(newRow)
5. downloads.downloadedBytes = sum(all segments' downloadedBytes)  // same tx
6. return newId
```

Preconditions (checked by the caller, the supervisor, before calling):
`splitPoint` is strictly inside the victim's remaining range
(`startByte + liveDownloaded < splitPoint < endByteExclusive`),
both halves are ≥ 1 MiB (the 2 MiB remaining gate), and the victim's
worker has reported Split (i.e. it has stopped at the clip and
checkpointed). The split point is read back from
`victim.handle.clippedEndExclusive` (set by `trySteal`) — it is the
retained record of the split point and is never recomputed from live
progress at record time (contract §2.3). The transaction's own
re-check (step 2) is the commit gate against a victim that completed
first.

## Invariants (enforced by construction + tests, not by DB constraints)

1. **Coverage**: for a `RANGE` download, its segments are contiguous,
   non-overlapping, and cover `[0, totalBytes)` exactly once — before
   and after every split. (`SegmentPlanner.validateSplitTable`, sorting
   by `startByte`; asserted by the randomized simulation tests after
   every split step, SC-003.)
2. **One writer per byte**: a worker writes only inside its own
   segment's `[startByte, endByte]` as clipped by its handle's
   `clippedEndExclusive`; the supervisor never assigns the same
   segment to two workers at once (per-segment handle map +
   `putIfAbsent`, 2.1 rule, applied to the thief's handle too).
3. **Durability ordering**: segment bytes → `FileChannel.force(false)`
   → only then `segments.downloadedBytes` commit. The split record
   itself never writes a `downloadedBytes` value it did not read from
   the durable table (step 3 above).
4. **Total = sum**: `downloads.downloadedBytes` always equals the sum
   of its segments' `downloadedBytes` (single transaction — the split
   transaction and `checkpointSegments` alike).
5. **No second source of truth**: no sidecar file holds segment state.
   The `.part` file holds bytes only; the clip lives in memory on the
   victim's handle and is advisory until the split is recorded.
6. **Bounded rows**: each split creates two halves ≥ 1 MiB, so the
   segment-row count for a download is bounded by
   `totalBytes / 1 MiB` (64 rows for a 64 MiB file). Live workers are
   bounded separately by the per-file cap (FR-006) — rows and workers
   are different bounds, and the plan must not conflate them.
7. **No merge-back**: once recorded, a split is permanent (FR-018).
   A failed stolen half retries as an ordinary segment; its row is
   never merged back into the victim's row.

## State transitions (per segment; download-level machine unchanged)

```
PENDING --(worker assigned)--> RUNNING --(segment complete)--> DONE
   |                              |  (retryable failure / stall)
   |                              +--> PENDING (re-queued from durable offset)
   |                              |  (never-retry failure)
   +--(cancel)--> (row deleted with download, CASCADE)
RUNNING --(pause)--> PENDING (durable offset checkpointed first)
RUNNING --(split: victim stops at clip, Split reported)-->
        DONE (if durable == shortened length, in the split tx)
        --or-- RUNNING (if durable < shortened length; supervisor
                 relaunches a worker for the original segment —
                 T020a, tested by T020b)
        + new row PENDING (the stolen half, from the split point)
DONE --(validator mismatch on resume re-probe)--> PENDING, downloadedBytes=0
        (whole download restarts from zero; never splice)
```

Download-level completion gate: `COMPLETED` requires all segments
`DONE` **and** the unchanged single-pass verify+publish. A download
with any segment `FAILED` after its episode budget follows the
existing `ERROR → RETRY_WAIT → RUNNING` / `FAILED` path at the
download level; healthy segments (including stolen halves) are not
restarted.
